package dev.kxnar.bta.mesh;

import java.nio.*;
import java.util.ArrayDeque;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import static org.lwjgl.vulkan.VK13.*;
import static org.lwjgl.vulkan.KHRExternalMemoryFd.*;
import static org.lwjgl.vulkan.KHRExternalSemaphoreFd.*;
import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.*;
import static org.lwjgl.vulkan.KHRXlibSurface.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.glfw.GLFWNativeX11.*;
import static org.lwjgl.opengl.GL45.*;
import static org.lwjgl.opengl.EXTMemoryObject.*;
import static org.lwjgl.opengl.EXTMemoryObjectFD.*;
import static org.lwjgl.opengl.EXTSemaphoreFD.*;

/** One GL context, one physical GPU, one graphics/present queue. Ownership of
 * the exported storage moves on the GPU. Never map a terrain frame on the CPU. */
final class VulkanDevice {
    static final int M=1<<20, SIZE=128*M, MATRICES=64*M, FOG=MATRICES+256,
            PARAMS=FOG+256, INPUT=64*M+M/4, INDIRECT=65*M, INDICES=66*M, PIXELS=67*M;
    final ArrayDeque<Runnable> cleanup=new ArrayDeque<>();
    VkInstance instance;
    VkPhysicalDevice gpu;
    VkDevice device;
    String name;
    int family,glBuffer,glMemory,glReady,glDone;
    long surface,buffer,pool,ready,done;
    VkQueue queue;
    int maxDraws;
    private static final class Slot {
        VkCommandBuffer cmd;
        long fence,acquired;
        boolean busy;
    }
    private final Slot[] slots=new Slot[12];
    private int next;
    private Slot slot;
    VkCommandBuffer cmd;
    long waits;

    static void check(int status) {
        if (status!=VK_SUCCESS) throw new IllegalStateException("Vulkan result "+status);
    }

    static void require(boolean ok,String detail) {
        if (!ok) throw new IllegalStateException(detail);
    }

    void open(MemoryStack s) {
        long display=glfwGetX11Display(),window=glfwGetX11Window(glfwGetCurrentContext());
        require(display!=0 && window!=0,"X11 window required");
        var app=VkApplicationInfo.calloc(s).sType$Default().apiVersion(VK_API_VERSION_1_3)
                .pApplicationName(s.UTF8("BTA Java terrain"));
        var info=VkInstanceCreateInfo.calloc(s).sType$Default().pApplicationInfo(app)
                .ppEnabledExtensionNames(s.pointers(s.UTF8(VK_KHR_SURFACE_EXTENSION_NAME),s.UTF8(VK_KHR_XLIB_SURFACE_EXTENSION_NAME)));
        var p=s.mallocPointer(1);
        check(vkCreateInstance(info,null,p));
        instance=new VkInstance(p.get(0),info);
        cleanup.push(()->vkDestroyInstance(instance,null));
        var out=s.mallocLong(1);
        check(vkCreateXlibSurfaceKHR(instance,VkXlibSurfaceCreateInfoKHR.calloc(s).sType$Default()
                .dpy(display).window(window),null,out));
        surface=out.get(0);
        cleanup.push(()->vkDestroySurfaceKHR(instance,surface,null));
        var count=s.ints(0);
        check(vkEnumeratePhysicalDevices(instance,count,null));
        var devices=s.mallocPointer(count.get(0));
        check(vkEnumeratePhysicalDevices(instance,count,devices));
        var id=VkPhysicalDeviceIDProperties.calloc(s).sType$Default();
        var props=VkPhysicalDeviceProperties2.calloc(s).sType$Default().pNext(id);
        var uuid=s.malloc(16);
        require(glGetInteger(GL_NUM_DEVICE_UUIDS_EXT)==1,"ambiguous GL adapter");
        glGetUnsignedBytei_vEXT(GL_DEVICE_UUID_EXT,0,uuid);
        for (int i=0;i<devices.capacity();i++) {
            var candidate=new VkPhysicalDevice(devices.get(i),instance);
            vkGetPhysicalDeviceProperties2(candidate,props);
            if (id.deviceUUID().equals(uuid)) { gpu=candidate; break; }
        }
        require(gpu!=null,"Vulkan device does not match GL UUID");
        var properties=props.properties();
        name=properties.deviceNameString();
        var limits=properties.limits();
        maxDraws=(int)Math.min(Integer.MAX_VALUE,Integer.toUnsignedLong(limits.maxDrawIndirectCount()));
        var depthFormats=VkFormatProperties.malloc(s);
        vkGetPhysicalDeviceFormatProperties(gpu,VK_FORMAT_X8_D24_UNORM_PACK32,depthFormats);
        boolean d24=(depthFormats.optimalTilingFeatures()&VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT)!=0;
        System.out.println("VK_DEPTH hardware_d24="+d24+" target=D32_SFLOAT");
        require(properties.apiVersion()>=VK_API_VERSION_1_3 && properties.deviceType()!=VK_PHYSICAL_DEVICE_TYPE_CPU
                && Integer.toUnsignedLong(limits.maxStorageBufferRange())>=64*M && limits.minUniformBufferOffsetAlignment()<=256
                && glGetInteger64(GL_MAX_SHADER_STORAGE_BLOCK_SIZE)>=SIZE-PIXELS,"device limits");
        vkGetPhysicalDeviceQueueFamilyProperties(gpu,count,null);
        var families=VkQueueFamilyProperties.calloc(count.get(0),s);
        vkGetPhysicalDeviceQueueFamilyProperties(gpu,count,families);
        var ok=s.ints(0);
        int required=VK_QUEUE_GRAPHICS_BIT|VK_QUEUE_COMPUTE_BIT;
        for (;family<families.capacity();family++) {
            check(vkGetPhysicalDeviceSurfaceSupportKHR(gpu,family,surface,ok));
            if (ok.get(0)!=0 && (families.get(family).queueFlags()&required)==required) break;
        }
        require(family<families.capacity(),"no graphics and present queue");
        var clip=VkPhysicalDeviceDepthClipControlFeaturesEXT.calloc(s).sType$Default();
        var dynamic=VkPhysicalDeviceDynamicRenderingFeatures.calloc(s).sType$Default().pNext(clip.address());
        var f=VkPhysicalDeviceFeatures2.calloc(s).sType$Default().pNext(dynamic.address());
        vkGetPhysicalDeviceFeatures2(gpu,f);
        require(clip.depthClipControl() && dynamic.dynamicRendering() && f.features().multiDrawIndirect()
                && f.features().drawIndirectFirstInstance(),"indirect/dynamic/clip features "+f.features().multiDrawIndirect()+" "+dynamic.dynamicRendering()+" "+clip.depthClipControl());
        var queues=VkDeviceQueueCreateInfo.calloc(1,s);
        queues.get(0).sType$Default().queueFamilyIndex(family).pQueuePriorities(s.floats(1f));
        var features=VkPhysicalDeviceFeatures.calloc(s).multiDrawIndirect(true).drawIndirectFirstInstance(true);
        var create=VkDeviceCreateInfo.calloc(s).sType$Default().pNext(dynamic.address()).pQueueCreateInfos(queues)
                .pEnabledFeatures(features).ppEnabledExtensionNames(s.pointers(s.UTF8(VK_KHR_SWAPCHAIN_EXTENSION_NAME),
                    s.UTF8(VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME),s.UTF8(VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME),
                    s.UTF8("VK_EXT_depth_clip_control")));
        check(vkCreateDevice(gpu,create,null,p));
        device=new VkDevice(p.get(0),gpu,create);
        cleanup.push(()->vkDestroyDevice(device,null));
        vkGetDeviceQueue(device,family,0,p);
        queue=new VkQueue(p.get(0),device);
        check(vkCreateCommandPool(device,VkCommandPoolCreateInfo.calloc(s).sType$Default().queueFamilyIndex(family)
                .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT),null,out));
        pool=out.get(0);
        cleanup.push(()->vkDestroyCommandPool(device,pool,null));
        var cmds=s.mallocPointer(slots.length);
        check(vkAllocateCommandBuffers(device,VkCommandBufferAllocateInfo.calloc(s).sType$Default()
                .commandPool(pool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(slots.length),cmds));
        var fence=VkFenceCreateInfo.calloc(s).sType$Default();
        for (int i=0;i<slots.length;i++) {
            Slot entry=slots[i]=new Slot();
            entry.cmd=new VkCommandBuffer(cmds.get(i),device);
            check(vkCreateFence(device,fence,null,out));
            entry.fence=out.get(0);
            cleanup.push(()->vkDestroyFence(device,entry.fence,null));
            entry.acquired=semaphore(s,false);
            cleanup.push(()->vkDestroySemaphore(device,entry.acquired,null));
        }
        ready=semaphore(s,true);
        glReady=importSemaphore(s,ready);
        done=semaphore(s,true);
        glDone=importSemaphore(s,done);
        share(s);
        System.out.println("VK_DEVICE "+name+" uuid=matched queue="+family+" shared_bytes="+SIZE);
    }

    long allocate(MemoryStack s,VkMemoryRequirements req,long chain) {
        var props=VkPhysicalDeviceMemoryProperties.malloc(s);
        vkGetPhysicalDeviceMemoryProperties(gpu,props);
        for (int i=0;i<props.memoryTypeCount();i++) {
            if ((req.memoryTypeBits()&(1<<i))==0 ||
                    (props.memoryTypes(i).propertyFlags()&VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT)==0) continue;
            var mem=s.mallocLong(1);
            check(vkAllocateMemory(device,VkMemoryAllocateInfo.calloc(s).sType$Default().pNext(chain)
                    .memoryTypeIndex(i).allocationSize(req.size()),null,mem));
            return mem.get(0);
        }
        throw new IllegalStateException("No device-local memory");
    }

    private void share(MemoryStack s) {
        var ext=VkExternalMemoryBufferCreateInfo.calloc(s).sType$Default().handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT);
        var out=s.mallocLong(1);
        check(vkCreateBuffer(device,VkBufferCreateInfo.calloc(s).sType$Default().pNext(ext.address()).size(SIZE)
                .usage(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT|VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT|VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT
                    |VK_BUFFER_USAGE_TRANSFER_SRC_BIT|VK_BUFFER_USAGE_TRANSFER_DST_BIT|VK_BUFFER_USAGE_INDEX_BUFFER_BIT),null,out));
        buffer=out.get(0);
        cleanup.push(()->vkDestroyBuffer(device,buffer,null));
        var req=VkMemoryRequirements.malloc(s);
        vkGetBufferMemoryRequirements(device,buffer,req);
        var dedicated=VkMemoryDedicatedAllocateInfo.calloc(s).sType$Default().buffer(buffer);
        var export=VkExportMemoryAllocateInfo.calloc(s).sType$Default().pNext(dedicated.address()).handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT);
        long memory=allocate(s,req,export.address());
        var destroy=cleanup.pop();
        cleanup.push(()->vkFreeMemory(device,memory,null));
        cleanup.push(destroy);
        check(vkBindBufferMemory(device,buffer,memory,0));
        var fd=s.mallocInt(1);
        check(vkGetMemoryFdKHR(device,VkMemoryGetFdInfoKHR.calloc(s).sType$Default().memory(memory)
                .handleType(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT),fd));
        glMemory=glCreateMemoryObjectsEXT();
        cleanup.push(()->glDeleteMemoryObjectsEXT(glMemory));
        glMemoryObjectParameteriEXT(glMemory,GL_DEDICATED_MEMORY_OBJECT_EXT,GL_TRUE);
        glImportMemoryFdEXT(glMemory,req.size(),org.lwjgl.opengl.EXTMemoryObjectFD.GL_HANDLE_TYPE_OPAQUE_FD_EXT,fd.get(0));
        glBuffer=glCreateBuffers();
        cleanup.push(()->glDeleteBuffers(glBuffer));
        glNamedBufferStorageMemEXT(glBuffer,SIZE,glMemory,0);
        require(glGetNamedBufferParameteri(glBuffer,GL_BUFFER_SIZE)==SIZE,"external GL buffer");
    }

    long semaphore(MemoryStack s,boolean export) {
        var info=VkSemaphoreCreateInfo.calloc(s).sType$Default();
        if (export) info.pNext(VkExportSemaphoreCreateInfo.calloc(s).sType$Default().handleTypes(VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_FD_BIT));
        var out=s.mallocLong(1);
        check(vkCreateSemaphore(device,info,null,out));
        long sem=out.get(0);
        if (export) cleanup.push(()->vkDestroySemaphore(device,sem,null));
        return sem;
    }

    private int importSemaphore(MemoryStack s,long vk) {
        var fd=s.mallocInt(1);
        check(vkGetSemaphoreFdKHR(device,VkSemaphoreGetFdInfoKHR.calloc(s).sType$Default().semaphore(vk)
                .handleType(VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_FD_BIT),fd));
        int gl=org.lwjgl.opengl.EXTSemaphore.glGenSemaphoresEXT();
        cleanup.push(()->org.lwjgl.opengl.EXTSemaphore.glDeleteSemaphoresEXT(gl));
        glImportSemaphoreFdEXT(gl,org.lwjgl.opengl.EXTSemaphoreFD.GL_HANDLE_TYPE_OPAQUE_FD_EXT,fd.get(0));
        require(org.lwjgl.opengl.EXTSemaphore.glIsSemaphoreEXT(gl),"external semaphore");
        return gl;
    }

    private void transfer(MemoryStack s,boolean acquire) {
        var b=VkBufferMemoryBarrier.calloc(1,s);
        b.get(0).sType$Default().buffer(buffer).size(VK_WHOLE_SIZE)
                .srcQueueFamilyIndex(acquire ? VK_QUEUE_FAMILY_EXTERNAL : family)
                .dstQueueFamilyIndex(acquire ? family : VK_QUEUE_FAMILY_EXTERNAL)
                .srcAccessMask(acquire ? 0 : VK_ACCESS_MEMORY_WRITE_BIT|VK_ACCESS_MEMORY_READ_BIT)
                .dstAccessMask(acquire ? VK_ACCESS_MEMORY_WRITE_BIT|VK_ACCESS_MEMORY_READ_BIT : 0);
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,0,null,b,null);
    }

    long begin(MemoryStack s) {
        slot=slots[next];
        next=(next+1)%slots.length;
        if (slot.busy) {
            if (vkGetFenceStatus(device,slot.fence)!=VK_SUCCESS) {
                waits++;
                check(vkWaitForFences(device,slot.fence,true,5_000_000_000L));
            }
            check(vkResetFences(device,slot.fence));
            slot.busy=false;
        }
        cmd=slot.cmd;
        check(vkResetCommandBuffer(cmd,0));
        check(vkBeginCommandBuffer(cmd,VkCommandBufferBeginInfo.calloc(s).sType$Default()
                .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)));
        transfer(s,true);
        return slot.acquired;
    }

    void send(MemoryStack s,long present) {
        transfer(s,false);
        check(vkEndCommandBuffer(cmd));
        var info=VkSubmitInfo.calloc(s).sType$Default().pCommandBuffers(s.pointers(cmd))
                .pWaitSemaphores(present==0 ? s.longs(ready) : s.longs(ready,slot.acquired))
                .waitSemaphoreCount(present==0 ? 1 : 2)
                .pWaitDstStageMask(present==0 ? s.ints(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT)
                        : s.ints(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT))
                .pSignalSemaphores(present==0 ? s.longs(done) : s.longs(done,present));
        var bufs=s.ints(glBuffer);
        org.lwjgl.opengl.EXTSemaphore.nglSignalSemaphoreEXT(glReady,1,org.lwjgl.system.MemoryUtil.memAddress(bufs),0,0,0);
        glFlush();
        check(vkQueueSubmit(queue,info,slot.fence));
        slot.busy=true;
        org.lwjgl.opengl.EXTSemaphore.nglWaitSemaphoreEXT(glDone,1,org.lwjgl.system.MemoryUtil.memAddress(bufs),0,0,0);
    }

    void idle() {
        if (device!=null) { glFinish(); vkDeviceWaitIdle(device); }
    }

    void close() {
        idle();
        while (!cleanup.isEmpty()) cleanup.pop().run();
    }
}
