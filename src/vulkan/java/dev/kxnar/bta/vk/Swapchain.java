package dev.kxnar.bta.vk;

import org.lwjgl.vulkan.*;
import org.lwjgl.system.MemoryStack;

import static org.lwjgl.vulkan.VK13.*;
import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.*;
import static dev.kxnar.bta.vk.Device.*;

/** Use the existing GLFW X11 window. Acquire semaphores belong to submission
 * slots, render-finished semaphores to swapchain images. */
final class Swapchain {
    private final Device v;
    private long chain;
    private long[] images,finished;
    private int width,height;
    private boolean vsync,outdated;
    long presents;
    Swapchain(Device v) { this.v=v; }

    void close() {
        if (chain==0) return;
        check(vkDeviceWaitIdle(v.dev));
        if (finished!=null) for (long sem:finished) vkDestroySemaphore(v.dev,sem,null);
        vkDestroySwapchainKHR(v.dev,chain,null);
        finished=null;
        chain=0;
    }

    private boolean create(MemoryStack s,int w,int h,boolean limit) {
        close();
        var caps=VkSurfaceCapabilitiesKHR.malloc(s);
        check(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(v.physical,v.surface,caps));
        if (caps.currentExtent().width()!=w || caps.currentExtent().height()!=h) return false;
        need((caps.supportedUsageFlags()&VK_IMAGE_USAGE_TRANSFER_DST_BIT)!=0
                && (caps.supportedCompositeAlpha()&VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)!=0
                && caps.currentTransform()==VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR,"unsupported surface");
        var count=s.ints(0);
        check(vkGetPhysicalDeviceSurfaceFormatsKHR(v.physical,v.surface,count,null));
        var formats=VkSurfaceFormatKHR.malloc(count.get(0),s);
        check(vkGetPhysicalDeviceSurfaceFormatsKHR(v.physical,v.surface,count,formats));
        boolean found=false;
        for (var fmt:formats) if (fmt.format()==VK_FORMAT_B8G8R8A8_UNORM && fmt.colorSpace()==VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) found=true;
        need(found,"BGRA8 surface required");
        int mode=VK_PRESENT_MODE_FIFO_KHR;
        if (!limit) {
            check(vkGetPhysicalDeviceSurfacePresentModesKHR(v.physical,v.surface,count,null));
            var modes=s.mallocInt(count.get(0));
            check(vkGetPhysicalDeviceSurfacePresentModesKHR(v.physical,v.surface,count,modes));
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
        check(vkCreateSwapchainKHR(v.dev,info,null,out));
        chain=out.get(0);
        check(vkGetSwapchainImagesKHR(v.dev,chain,count,null));
        var handles=s.mallocLong(count.get(0));
        check(vkGetSwapchainImagesKHR(v.dev,chain,count,handles));
        images=new long[count.get(0)];
        finished=new long[images.length];
        for (int i=0;i<images.length;i++) {
            images[i]=handles.get(i);
            finished[i]=v.semaphore(s);
        }
        width=w; height=h; vsync=limit; outdated=false;
        System.out.println("VK_SWAPCHAIN "+w+"x"+h+" images="+images.length+" mode="+mode);
        return true;
    }

    boolean present(MemoryStack s,Texture target,int w,int h) {
        boolean limit=Commands.sync;
        if ((chain==0 || w!=width || h!=height || limit!=vsync || outdated) && !create(s,w,h,limit)) return false;
        var index=s.ints(0);
        long acquire=v.slot.acquire;
        int r=vkAcquireNextImageKHR(v.dev,chain,5_000_000_000L,acquire,0,index);
        if (r==VK_ERROR_OUT_OF_DATE_KHR) { close(); return false; }
        if (r==VK_SUBOPTIMAL_KHR) outdated=true; else check(r);
        int i=index.get(0);
        long image=images[i];
        target.layout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        v.barrier(image,VK_IMAGE_ASPECT_COLOR_BIT,0,1,VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        var region=VkImageBlit.calloc(1,s);
        var blit=region.get(0);
        blit.srcSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT,0,0,1);
        blit.dstSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT,0,0,1);
        blit.srcOffsets(0).set(0,target.h,0);
        blit.srcOffsets(1).set(target.w,0,1);
        blit.dstOffsets(1).set(w,h,1);
        vkCmdBlitImage(v.cmd,target.id,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,image,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,region,VK_FILTER_NEAREST);
        v.barrier(image,VK_IMAGE_ASPECT_COLOR_BIT,0,1,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,VK_IMAGE_LAYOUT_PRESENT_SRC_KHR);
        v.send(finished[i]);
        v.begin();
        var info=VkPresentInfoKHR.calloc(s).sType$Default().pWaitSemaphores(s.longs(finished[i]))
                .swapchainCount(1).pSwapchains(s.longs(chain)).pImageIndices(index);
        r=vkQueuePresentKHR(v.queue,info);
        if (r==VK_ERROR_OUT_OF_DATE_KHR) { close(); return false; }
        if (r==VK_SUBOPTIMAL_KHR) outdated=true; else check(r);
        presents++;
        return true;
    }
}
