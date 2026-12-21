package dev.kxnar.bta.vk;

import java.nio.*;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import static org.lwjgl.vulkan.VK13.*;
import static dev.kxnar.bta.vk.Device.*;

/** Vulkan attachment and sampled texture. BTA uses bottom-origin coordinates,
 * so only the final swapchain blit flips the rows. */
final class Texture {
    long id,mem,view,target,sampler,bytes;
    int w,h,format,aspect,levels,layout;
    int min=9986,mag=9729,u=10497,v=10497,max=1000,base;
    float bias;
    boolean depth,surface;
    private int written;
    private int[] bounds;

    void allocate(int width,int height,int fmt,boolean mip) {
        if (id!=0) release();
        need(width>0 && height>0 && width<=gpu.maximum && height<=gpu.maximum,"texture extent "+width+"x"+height);
        w=width;h=height;
        format=fmt;
        depth=fmt==VK_FORMAT_D32_SFLOAT;
        aspect=depth ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
        levels=mip ? 32-Integer.numberOfLeadingZeros(Math.max(w,h)) : 1;
        layout=VK_IMAGE_LAYOUT_UNDEFINED;
        written=0;
        try (var s=MemoryStack.stackPush()) {
            var info=VkImageCreateInfo.calloc(s).sType$Default().imageType(VK_IMAGE_TYPE_2D).format(format)
                    .mipLevels(levels).arrayLayers(1).samples(VK_SAMPLE_COUNT_1_BIT)
                    .usage(VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_TRANSFER_SRC_BIT|VK_IMAGE_USAGE_SAMPLED_BIT|
                            (depth ? VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT : VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT));
            info.extent().set(w,h,1);
            var out=s.mallocLong(1);
            check(vkCreateImage(gpu.dev,info,null,out));
            id=out.get(0);
            var req=VkMemoryRequirements.malloc(s);
            vkGetImageMemoryRequirements(gpu.dev,id,req);
            bytes=req.size();
            mem=gpu.allocate(s,req,false);
            check(vkBindImageMemory(gpu.dev,id,mem,0));
            var vi=VkImageViewCreateInfo.calloc(s).sType$Default().image(id).format(format).viewType(VK_IMAGE_VIEW_TYPE_2D);
            vi.subresourceRange().set(aspect,0,levels,0,1);
            check(vkCreateImageView(gpu.dev,vi,null,out));
            view=target=out.get(0);
            if (levels>1) {
                vi.subresourceRange().levelCount(1);
                check(vkCreateImageView(gpu.dev,vi,null,out));
                target=out.get(0);
            }
        }
    }

    void release() {
        if (id==0) return;
        gpu.endPass();
        long handle=id,allocation=mem,a=view,b=target,n=bytes;
        resetSampler();
        gpu.slot.retired.add(()->{
            if (a!=b) vkDestroyImageView(gpu.dev,b,null);
            vkDestroyImageView(gpu.dev,a,null);
            vkDestroyImage(gpu.dev,handle,null);
            vkFreeMemory(gpu.dev,allocation,null);
            gpu.allocated-=n;
        });
        id=view=target=mem=bytes=0;
    }

    void resetSampler() {
        if (sampler!=0) {
            long old=sampler;
            gpu.slot.retired.add(()->vkDestroySampler(gpu.dev,old,null));
            sampler=0;
        }
    }

    int param(int name) {
        return switch(name) {
            case 10241 -> min; case 10240 -> mag; case 10242 -> u; case 10243 -> v;
            case 33084 -> base; case 33085 -> max; default -> 0;
        };
    }

    void param(int name,int value) {
        if (param(name)==value) return;
        switch(name) {
            case 10241 -> min=value; case 10240 -> mag=value; case 10242 -> u=value; case 10243 -> v=value;
            case 33084 -> base=value; case 33085 -> max=value;
            default -> { return; }
        }
        resetSampler();
    }

    static int wrap(int value) {
        return switch(value) {
            case 10497 -> VK_SAMPLER_ADDRESS_MODE_REPEAT;
            case 33648 -> VK_SAMPLER_ADDRESS_MODE_MIRRORED_REPEAT;
            case 33069 -> VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER;
            default -> VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
        };
    }

    long sampler() {
        if (sampler!=0) return sampler;
        try (var s=MemoryStack.stackPush()) {
            boolean linear=min==9729 || min==9985 || min==9987;
            var info=VkSamplerCreateInfo.calloc(s).sType$Default()
                    .minFilter(linear ? VK_FILTER_LINEAR : VK_FILTER_NEAREST)
                    .magFilter(mag==9729 ? VK_FILTER_LINEAR : VK_FILTER_NEAREST)
                    .mipmapMode(min>=9986 ? VK_SAMPLER_MIPMAP_MODE_LINEAR : VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(wrap(u)).addressModeV(wrap(v)).mipLodBias(bias)
                    .minLod(base).maxLod(min<9984 ? base : Math.min(max,levels-1));
            var out=s.mallocLong(1);
            check(vkCreateSampler(gpu.dev,info,null,out));
            return sampler=out.get(0);
        }
    }

    void layout(int next) {
        if (layout!=next) {
            gpu.barrier(id,aspect,0,levels,layout,next);
            layout=next;
            written=0;
        }
    }

    // A layout change already orders preceding copies. In a single layout
    // the initial atlas and animated tiles can overwrite one another. Track
    // a conservative bounding rectangle per mip since its last dependency.
    void transfer(int level,int x,int y,int width,int height) {
        layout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        if (bounds==null || bounds.length<levels*4) bounds=new int[levels*4];
        int at=level*4,bit=1<<level,right=x+width,top=y+height;
        if ((written&bit)!=0) {
            if (x<bounds[at+2] && right>bounds[at] && y<bounds[at+3] && top>bounds[at+1]) {
                gpu.barrier(id,aspect,level,1,layout,layout);
            } else {
                x=Math.min(x,bounds[at]);y=Math.min(y,bounds[at+1]);
                right=Math.max(right,bounds[at+2]);top=Math.max(top,bounds[at+3]);
            }
        }
        bounds[at]=x;bounds[at+1]=y;bounds[at+2]=right;bounds[at+3]=top;
        written|=bit;
    }

    VkBufferImageCopy.Buffer region(MemoryStack s,int offset,int level,int x,int y,int width,int height) {
        var copies=VkBufferImageCopy.calloc(1,s);
        var c=copies.get(0).bufferOffset(offset);
        c.imageSubresource().set(aspect,level,0,1);
        c.imageOffset().set(x,y,0);
        c.imageExtent().set(width,height,1);
        return copies;
    }

    void upload(int level,int x,int y,int width,int height,int pixelFormat,ByteBuffer data) {
        if (data==null || width<=0 || height<=0) return;
        need(level<levels && x>=0 && y>=0 && x+width<=Math.max(1,w>>level) && y+height<=Math.max(1,h>>level),"texture update outside mip");
        int n=width*height*4;
        int at=gpu.reserve(n,16);
        ByteBuffer dst=gpu.slot.arena.mapped;
        if (pixelFormat==6408) dst.put(at,data,data.position(),n);
        else if (pixelFormat==6407) {
            for (int i=0,j=data.position();i<n;i+=4,j+=3) {
                dst.put(at+i,data.get(j)).put(at+i+1,data.get(j+1)).put(at+i+2,data.get(j+2)).put(at+i+3,(byte)255);
            }
        } else throw new IllegalStateException("unsupported pixel format "+pixelFormat);
        gpu.endPass();
        transfer(level,x,y,width,height);
        try (var s=MemoryStack.stackPush()) {
            vkCmdCopyBufferToImage(gpu.cmd,gpu.slot.arena.id,id,layout,region(s,at,level,x,y,width,height));
        }
    }

    void read(int level,int x,int y,int width,int height,ByteBuffer out) {
        int n=width*height*4;
        gpu.endPass();
        var dst=gpu.buffer(n,true);
        try (var s=MemoryStack.stackPush()) {
            layout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            vkCmdCopyImageToBuffer(gpu.cmd,id,layout,dst.id,region(s,0,level,x,y,width,height));
            gpu.sync();
            out.put(out.position(),dst.mapped,0,n);
        } finally { dst.free(); }
    }
}
