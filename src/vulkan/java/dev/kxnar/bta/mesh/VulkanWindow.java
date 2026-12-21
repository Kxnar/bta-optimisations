package dev.kxnar.bta.mesh;

import org.lwjgl.vulkan.*;
import org.lwjgl.system.MemoryStack;
import net.minecraft.client.option.GameSettings;
import static org.lwjgl.vulkan.VK13.*;
import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.*;
import static dev.kxnar.bta.mesh.VulkanDevice.*;

/** Use the existing GLFW X11 window. Acquire semaphores belong to submission
 * slots, render-finished semaphores to swapchain images. */
final class VulkanWindow {
    private final VulkanDevice v;
    private long chain;
    private long[] images,finished;
    private int width,height;
    private boolean vsync,outdated;
    long presents;
    VulkanWindow(VulkanDevice v) { this.v=v; }

    void close() {
        if (chain==0) return;
        v.idle();
        if (finished!=null) for (long sem:finished) vkDestroySemaphore(v.device,sem,null);
        vkDestroySwapchainKHR(v.device,chain,null);
        finished=null;
        chain=0;
    }

    private boolean create(MemoryStack s,int w,int h,boolean limit) {
        close();
        var caps=VkSurfaceCapabilitiesKHR.malloc(s);
        check(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(v.gpu,v.surface,caps));
        if (caps.currentExtent().width()!=w || caps.currentExtent().height()!=h) return false;
        require((caps.supportedUsageFlags()&VK_IMAGE_USAGE_TRANSFER_DST_BIT)!=0
                && (caps.supportedCompositeAlpha()&VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)!=0
                && caps.currentTransform()==VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR,"unsupported surface");
        var count=s.ints(0);
        check(vkGetPhysicalDeviceSurfaceFormatsKHR(v.gpu,v.surface,count,null));
        var formats=VkSurfaceFormatKHR.malloc(count.get(0),s);
        check(vkGetPhysicalDeviceSurfaceFormatsKHR(v.gpu,v.surface,count,formats));
        boolean found=false;
        for (var fmt:formats) if (fmt.format()==VK_FORMAT_B8G8R8A8_UNORM && fmt.colorSpace()==VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) found=true;
        require(found,"BGRA8 surface required");
        int mode=VK_PRESENT_MODE_FIFO_KHR;
        if (!limit) {
            check(vkGetPhysicalDeviceSurfacePresentModesKHR(v.gpu,v.surface,count,null));
            var modes=s.mallocInt(count.get(0));
            check(vkGetPhysicalDeviceSurfacePresentModesKHR(v.gpu,v.surface,count,modes));
            for (int i=0;i<modes.capacity();i++) {
                if (modes.get(i)==VK_PRESENT_MODE_MAILBOX_KHR) mode=VK_PRESENT_MODE_MAILBOX_KHR;
                if (modes.get(i)==VK_PRESENT_MODE_IMMEDIATE_KHR) { mode=VK_PRESENT_MODE_IMMEDIATE_KHR; break; }
            }
        }
        int n=Math.max(3,caps.minImageCount());
        if (caps.maxImageCount()!=0) n=Math.min(n,caps.maxImageCount());
        var info=VkSwapchainCreateInfoKHR.calloc(s).sType$Default().surface(v.surface).minImageCount(n)
                .imageFormat(VK_FORMAT_B8G8R8A8_UNORM).imageColorSpace(VK_COLOR_SPACE_SRGB_NONLINEAR_KHR)
                .imageExtent(caps.currentExtent()).imageArrayLayers(1).imageUsage(VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                .preTransform(caps.currentTransform()).compositeAlpha(VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)
                .presentMode(mode).clipped(true);
        var out=s.mallocLong(1);
        check(vkCreateSwapchainKHR(v.device,info,null,out));
        chain=out.get(0);
        check(vkGetSwapchainImagesKHR(v.device,chain,count,null));
        var handles=s.mallocLong(count.get(0));
        check(vkGetSwapchainImagesKHR(v.device,chain,count,handles));
        images=new long[count.get(0)];
        finished=new long[images.length];
        for (int i=0;i<images.length;i++) {
            images[i]=handles.get(i);
            finished[i]=v.semaphore(s,false);
        }
        width=w; height=h; vsync=limit; outdated=false;
        System.out.println("VK_SWAPCHAIN "+w+"x"+h+" images="+images.length+" mode="+mode);
        return true;
    }

    boolean present(MemoryStack s,int w,int h) {
        boolean limit=GameSettings.ENABLE_VSYNC.value;
        if ((chain==0 || w!=width || h!=height || limit!=vsync || outdated) && !create(s,w,h,limit)) return false;
        var index=s.ints(0);
        long acquire=v.begin(s);
        int r=vkAcquireNextImageKHR(v.device,chain,5_000_000_000L,acquire,0,index);
        if (r==VK_ERROR_OUT_OF_DATE_KHR) { close(); return false; }
        if (r==VK_SUBOPTIMAL_KHR) outdated=true; else check(r);
        int i=index.get(0);
        long image=images[i];
        TerrainPass.barrier(s,v.cmd,image,VK_IMAGE_ASPECT_COLOR_BIT,1,VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        vkCmdCopyBufferToImage(v.cmd,v.buffer,image,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                TerrainPass.region(s,PIXELS,VK_IMAGE_ASPECT_COLOR_BIT,1,w,h));
        TerrainPass.barrier(s,v.cmd,image,VK_IMAGE_ASPECT_COLOR_BIT,1,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,VK_IMAGE_LAYOUT_PRESENT_SRC_KHR);
        v.send(s,finished[i]);
        var info=VkPresentInfoKHR.calloc(s).sType$Default().pWaitSemaphores(s.longs(finished[i]))
                .swapchainCount(1).pSwapchains(s.longs(chain)).pImageIndices(index);
        r=vkQueuePresentKHR(v.queue,info);
        if (r==VK_ERROR_OUT_OF_DATE_KHR) { close(); return false; }
        if (r==VK_SUBOPTIMAL_KHR) outdated=true; else check(r);
        presents++;
        return true;
    }
}
