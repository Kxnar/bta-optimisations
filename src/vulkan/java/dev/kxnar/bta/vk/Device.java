package dev.kxnar.bta.vk;

import java.nio.*;
import java.util.*;
import org.lwjgl.system.*;
import org.lwjgl.vulkan.*;
import dev.kxnar.bta.mesh.TerrainPackets;
import static org.lwjgl.vulkan.VK13.*;
import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.*;
import static org.lwjgl.vulkan.KHRXlibSurface.*;
import static org.lwjgl.glfw.GLFWNativeX11.*;

/** Single Vulkan queue, two independently fenced upload rings. Resources die
 * after the frame that last referenced them, even on a live atlas rebuild. */
final class Device {
    static final int M=1<<20;
    static void check(int r) { if (r!=VK_SUCCESS) throw new IllegalStateException("VkResult "+r); }
    static void need(boolean b,String reason) { if (!b) throw new IllegalStateException(reason); }
    static final Device gpu=new Device();
    VkInstance instance;
    VkPhysicalDevice physical;
    VkDevice dev;
    VkQueue queue;
    long surface,commandPool;
    int family,alignment,maximum,storageAlignment,storageLimit;
    float nsPerTick;
    String name;
    int[] types;
    final Deque<Runnable> cleanup=new ArrayDeque<>();
    final Slot[] frames={new Slot(),new Slot()};
    static final class Slot {
        VkCommandBuffer cmd;
        Buffer arena;
        long fence,acquire;
        boolean busy;
        int used;
        final DrawCommands.Cache cache=new DrawCommands.Cache();
        final List<Runnable> retired=new ArrayList<>();
    }
    Slot slot;
    int cursor;
    long sent,allocated,peak,upload,waitNs;
    VkCommandBuffer cmd;
    boolean rendering,waitAcquire;
    Texture color,depth;
    long lastPipeline;

    private boolean compatible(VkPhysicalDevice candidate) {
        try (var s=MemoryStack.stackPush()) {
            var count=s.ints(0);
            check(vkEnumerateDeviceExtensionProperties(candidate,(ByteBuffer)null,count,null));
            var list=VkExtensionProperties.malloc(count.get(0),s);
            check(vkEnumerateDeviceExtensionProperties(candidate,(ByteBuffer)null,count,list));
            Set<String> needed=new HashSet<>(Set.of(VK_KHR_SWAPCHAIN_EXTENSION_NAME,
                    "VK_KHR_push_descriptor","VK_EXT_depth_clip_control"));
            for (var entry:list) needed.remove(entry.extensionNameString());
            if (!needed.isEmpty()) return false;
            var push=VkPhysicalDevicePushDescriptorPropertiesKHR.calloc(s).sType$Default();
            vkGetPhysicalDeviceProperties2(candidate,VkPhysicalDeviceProperties2.calloc(s).sType$Default().pNext(push.address()));
            if (push.maxPushDescriptors()<(TerrainPackets.ENABLED?13:12)) return false;
            var format=VkFormatProperties.malloc(s);
            vkGetPhysicalDeviceFormatProperties(candidate,VK_FORMAT_D32_SFLOAT,format);
            int usage=VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT|VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT;
            return (format.optimalTilingFeatures()&usage)==usage;
        }
    }

    void open(long window) {
        try (var s=MemoryStack.stackPush()) {
            var app=VkApplicationInfo.calloc(s).sType$Default().apiVersion(VK_API_VERSION_1_3).pApplicationName(s.UTF8("BTA Vulkan"));
            var info=VkInstanceCreateInfo.calloc(s).sType$Default().pApplicationInfo(app)
                    .ppEnabledExtensionNames(s.pointers(s.UTF8(VK_KHR_SURFACE_EXTENSION_NAME),s.UTF8(VK_KHR_XLIB_SURFACE_EXTENSION_NAME)));
            var p=s.mallocPointer(1);
            check(vkCreateInstance(info,null,p));
            instance=new VkInstance(p.get(0),info);
            cleanup.push(()->vkDestroyInstance(instance,null));
            var out=s.mallocLong(1);
            check(vkCreateXlibSurfaceKHR(instance,VkXlibSurfaceCreateInfoKHR.calloc(s).sType$Default()
                    .dpy(glfwGetX11Display()).window(glfwGetX11Window(window)),null,out));
            surface=out.get(0);
            cleanup.push(()->vkDestroySurfaceKHR(instance,surface,null));
            var count=s.ints(0);
            check(vkEnumeratePhysicalDevices(instance,count,null));
            var devices=s.mallocPointer(count.get(0));
            check(vkEnumeratePhysicalDevices(instance,count,devices));
            var props=VkPhysicalDeviceProperties.malloc(s);
            var clip=VkPhysicalDeviceDepthClipControlFeaturesEXT.calloc(s).sType$Default();
            var dyn=VkPhysicalDeviceDynamicRenderingFeatures.calloc(s).sType$Default().pNext(clip.address());
            var f=VkPhysicalDeviceFeatures2.calloc(s).sType$Default().pNext(dyn.address());
            for (int i=0;i<devices.capacity();i++) {
                var candidate=new VkPhysicalDevice(devices.get(i),instance);
                vkGetPhysicalDeviceProperties(candidate,props);
                if (props.apiVersion()<VK_API_VERSION_1_3 || props.deviceType()==VK_PHYSICAL_DEVICE_TYPE_CPU
                        || !compatible(candidate)) continue;
                vkGetPhysicalDeviceFeatures2(candidate,f);
                if (!f.features().geometryShader() || !f.features().multiDrawIndirect() ||
                        !dyn.dynamicRendering() || !clip.depthClipControl()
                        || TerrainPackets.ENABLED && !f.features().drawIndirectFirstInstance()) continue;
                vkGetPhysicalDeviceQueueFamilyProperties(candidate,count,null);
                var families=VkQueueFamilyProperties.calloc(count.get(0),s);
                vkGetPhysicalDeviceQueueFamilyProperties(candidate,count,families);
                var ok=s.ints(0);
                for (family=0;family<families.capacity();family++) {
                    check(vkGetPhysicalDeviceSurfaceSupportKHR(candidate,family,surface,ok));
                    int required=VK_QUEUE_GRAPHICS_BIT|(TerrainPackets.COMPUTE?VK_QUEUE_COMPUTE_BIT:0);
                    if (ok.get(0)!=0 && (families.get(family).queueFlags()&required)==required) break;
                }
                if (family<families.capacity()) { physical=candidate; break; }
            }
            need(physical!=null,"No suitable Vulkan 1.3 device for these features. Start the separate stock client.");
            name=props.deviceNameString();
            alignment=Math.max(16,(int)props.limits().minUniformBufferOffsetAlignment());
            storageAlignment=Math.max(16,(int)props.limits().minStorageBufferOffsetAlignment());
            storageLimit=props.limits().maxStorageBufferRange();
            maximum=props.limits().maxImageDimension2D();
            nsPerTick=props.limits().timestampPeriod();
            var queues=VkDeviceQueueCreateInfo.calloc(1,s);
            queues.get(0).sType$Default().queueFamilyIndex(family).pQueuePriorities(s.floats(1));
            var enabled=VkPhysicalDeviceFeatures.calloc(s).geometryShader(true).multiDrawIndirect(true)
                    .drawIndirectFirstInstance(TerrainPackets.ENABLED);
            var create=VkDeviceCreateInfo.calloc(s).sType$Default().pNext(dyn.address()).pEnabledFeatures(enabled)
                    .pQueueCreateInfos(queues).ppEnabledExtensionNames(s.pointers(s.UTF8(VK_KHR_SWAPCHAIN_EXTENSION_NAME),
                        s.UTF8("VK_KHR_push_descriptor"),s.UTF8("VK_EXT_depth_clip_control")));
            check(vkCreateDevice(physical,create,null,p));
            dev=new VkDevice(p.get(0),physical,create);
            cleanup.push(()->vkDestroyDevice(dev,null));
            vkGetDeviceQueue(dev,family,0,p);
            queue=new VkQueue(p.get(0),dev);
            var memory=VkPhysicalDeviceMemoryProperties.malloc(s);
            vkGetPhysicalDeviceMemoryProperties(physical,memory);
            types=new int[memory.memoryTypeCount()];
            for (int i=0;i<types.length;i++) types[i]=memory.memoryTypes(i).propertyFlags();
            check(vkCreateCommandPool(dev,VkCommandPoolCreateInfo.calloc(s).sType$Default().queueFamilyIndex(family)
                    .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT),null,out));
            commandPool=out.get(0);
            cleanup.push(()->vkDestroyCommandPool(dev,commandPool,null));
            var cmds=s.mallocPointer(frames.length);
            check(vkAllocateCommandBuffers(dev,VkCommandBufferAllocateInfo.calloc(s).sType$Default()
                    .commandPool(commandPool).commandBufferCount(frames.length),cmds));
            for (Slot frame:frames) {
                frame.cmd=new VkCommandBuffer(cmds.get(),dev);
                check(vkCreateFence(dev,VkFenceCreateInfo.calloc(s).sType$Default(),null,out));
                frame.fence=out.get(0);
                frame.acquire=semaphore(s);
                frame.arena=buffer(32*M,true);
                cleanup.push(()->{
                    frame.arena.free();
                    vkDestroyFence(dev,frame.fence,null);
                    vkDestroySemaphore(dev,frame.acquire,null);
                });
            }
        }
        begin();
        System.out.println("VULKAN_ONLY api=none device="+name+" queue="+family+" frames="+frames.length);
    }

    long semaphore(MemoryStack s) {
        var out=s.mallocLong(1);
        check(vkCreateSemaphore(dev,VkSemaphoreCreateInfo.calloc(s).sType$Default(),null,out));
        return out.get(0);
    }

    long allocate(MemoryStack s,VkMemoryRequirements r,boolean host) {
        int flags=host ? VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT : VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
        for (int i=0;i<types.length;i++) if ((r.memoryTypeBits()&(1<<i))!=0 && (types[i]&flags)==flags) {
            var addr=s.mallocLong(1);
            check(vkAllocateMemory(dev,VkMemoryAllocateInfo.calloc(s).sType$Default().allocationSize(r.size()).memoryTypeIndex(i),null,addr));
            allocated+=r.size();
            peak=Math.max(peak,allocated);
            return addr.get(0);
        }
        throw new IllegalStateException("No compatible Vulkan heap");
    }

    static final class Buffer {
        long id,memory,size;
        ByteBuffer mapped;
        void free() {
            if (mapped!=null) vkUnmapMemory(gpu.dev,memory);
            vkDestroyBuffer(gpu.dev,id,null);
            vkFreeMemory(gpu.dev,memory,null);
            gpu.allocated-=size;
        }
    }

    Buffer buffer(int length,boolean host) {
        var b=new Buffer();
        try (var s=MemoryStack.stackPush()) {
            var out=s.mallocLong(1);
            check(vkCreateBuffer(dev,VkBufferCreateInfo.calloc(s).sType$Default().size(length)
                    .usage(VK_BUFFER_USAGE_TRANSFER_SRC_BIT|VK_BUFFER_USAGE_TRANSFER_DST_BIT|VK_BUFFER_USAGE_VERTEX_BUFFER_BIT|
                           VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT|VK_BUFFER_USAGE_INDEX_BUFFER_BIT|VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT|
                           (TerrainPackets.ENABLED?VK_BUFFER_USAGE_STORAGE_BUFFER_BIT:0)),null,out));
            b.id=out.get(0);
            var r=VkMemoryRequirements.malloc(s);
            vkGetBufferMemoryRequirements(dev,b.id,r);
            b.size=r.size();
            b.memory=allocate(s,r,host);
            check(vkBindBufferMemory(dev,b.id,b.memory,0));
            if (host) {
                var p=s.mallocPointer(1);
                check(vkMapMemory(dev,b.memory,0,length,0,p));
                b.mapped=MemoryUtil.memByteBuffer(p.get(0),length);
            }
            return b;
        }
    }

    int reserve(int bytes,int align) {
        int start=(slot.used+align-1)&-align;
        if (start+bytes>slot.arena.mapped.capacity()) {
            sync();
            start=0;
        }
        need(bytes<=slot.arena.mapped.capacity(),"upload exceeds ring "+bytes);
        slot.used=start+bytes;
        upload+=bytes;
        return start;
    }

    void begin() {
        slot=frames[cursor++%frames.length];
        if (slot.busy) {
            if (vkGetFenceStatus(dev,slot.fence)!=VK_SUCCESS) {
                long t=System.nanoTime();
                check(vkWaitForFences(dev,slot.fence,true,10_000_000_000L));
                waitNs+=System.nanoTime()-t;
            }
            check(vkResetFences(dev,slot.fence));
            slot.busy=false;
        }
        for (var free:slot.retired) free.run();
        slot.retired.clear();
        slot.cache.begin();
        slot.used=DrawCommands.PREFIX;
        cmd=slot.cmd;
        try (var s=MemoryStack.stackPush()) {
            check(vkResetCommandBuffer(cmd,0));
            check(vkBeginCommandBuffer(cmd,VkCommandBufferBeginInfo.calloc(s).sType$Default()
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)));
        }
        lastPipeline=0;
    }

    void endPass() {
        if (rendering) { vkCmdEndRendering(cmd); rendering=false; }
    }

    void send(long signal) {
        endPass();
        check(vkEndCommandBuffer(cmd));
        try (var s=MemoryStack.stackPush()) {
            var info=VkSubmitInfo.calloc(s).sType$Default().pCommandBuffers(s.pointers(cmd));
            // A screenshot or an arena flush can submit before presentation.
            // Wait on the acquire semaphore exactly once, at the first use.
            if (waitAcquire) {
                int mask=VK_PIPELINE_STAGE_TRANSFER_BIT|(Swapchain.DIRECT?VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT:0);
                info.pWaitSemaphores(s.longs(slot.acquire)).waitSemaphoreCount(1).pWaitDstStageMask(s.ints(mask));
                waitAcquire=false;
            }
            if (signal!=0) info.pSignalSemaphores(s.longs(signal));
            check(vkQueueSubmit(queue,info,slot.fence));
        }
        slot.busy=true;
        sent++;
    }

    void sync() {
        send(0);
        check(vkQueueWaitIdle(queue));
        begin();
    }

    void close() {
        if (dev!=null) {
            if (cmd!=null) send(0);
            vkDeviceWaitIdle(dev);
            for (var frame:frames) for (var r:frame.retired) r.run();
        }
        while (!cleanup.isEmpty()) cleanup.pop().run();
    }

    // Describe the actual last and next uses. A transfer of a texture or
    // presentation image does not need to stall independent vertex fetch.
    private static int stage(int layout) {
        return switch (layout) {
            case VK_IMAGE_LAYOUT_UNDEFINED -> VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
            case VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL -> VK_PIPELINE_STAGE_TRANSFER_BIT;
            case VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL -> VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
            case VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL ->
                    VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT|VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
            case VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL -> VK_PIPELINE_STAGE_VERTEX_SHADER_BIT
                    |VK_PIPELINE_STAGE_GEOMETRY_SHADER_BIT|VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
                    |(TerrainPackets.COMPUTE?VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT:0);
            case VK_IMAGE_LAYOUT_PRESENT_SRC_KHR -> VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT;
            default -> throw new IllegalStateException("unknown image layout "+layout);
        };
    }

    private static int access(int layout) {
        return switch (layout) {
            case VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_PRESENT_SRC_KHR -> 0;
            case VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL -> VK_ACCESS_TRANSFER_READ_BIT;
            case VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL -> VK_ACCESS_TRANSFER_WRITE_BIT;
            case VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL -> VK_ACCESS_COLOR_ATTACHMENT_READ_BIT|VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
            case VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL ->
                    VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT|VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
            case VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL -> VK_ACCESS_SHADER_READ_BIT;
            default -> throw new IllegalStateException("unknown image layout "+layout);
        };
    }

    void barrier(long image,int aspect,int mip,int count,int old,int layout) {
        endPass();
        try (var s=MemoryStack.stackPush()) {
            var b=VkImageMemoryBarrier.calloc(1,s);
            var e=b.get(0).sType$Default().image(image).oldLayout(old).newLayout(layout)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .srcAccessMask(access(old)).dstAccessMask(access(layout));
            e.subresourceRange().set(aspect,mip,count,0,1);
            // The presentable image is acquired at TRANSFER. Its first layout
            // transition must also be ordered after that semaphore wait.
            int src=old==VK_IMAGE_LAYOUT_UNDEFINED ? stage(layout) : stage(old);
            vkCmdPipelineBarrier(cmd,src,stage(layout),0,null,null,b);
        }
    }

    void bufferBarrier() {
        endPass();
        try (var s=MemoryStack.stackPush()) {
            var b=VkMemoryBarrier.calloc(1,s);
            b.get(0).sType$Default().srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT|VK_ACCESS_MEMORY_READ_BIT)
                    .dstAccessMask(VK_ACCESS_MEMORY_READ_BIT|VK_ACCESS_MEMORY_WRITE_BIT);
            vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,0,b,null,null);
        }
    }
}
