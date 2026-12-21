package dev.kxnar.bta.vk;

import java.nio.*;
import java.util.*;
import org.lwjgl.system.*;
import org.lwjgl.vulkan.*;
import static org.lwjgl.vulkan.VK13.*;
import static org.lwjgl.vulkan.KHRPushDescriptor.*;
import static dev.kxnar.bta.vk.Device.*;
import static dev.kxnar.bta.vk.Commands.*;

/** Pipelines keyed by the linked stages, target formats, vertex layout and
 * fixed-function state. Geometry, descriptors and constants live in frame order. */
final class Pipeline {
    long set,layout,created,indexed;
    static final int INDEX_LIMIT=65532;
    Device.Buffer indices;
    static final boolean SHARE=!Boolean.getBoolean("btaopt.directArrays");
    record Key(Program shader,int color,int depth,int mode,int face,int front,int compare,boolean writeZ,
               int mask,int src,int dst,boolean offset,long formats,long strides) {}
    final Map<Key,Long> pipelines=new HashMap<>();
    private static int stride(Attribute a) {
        if (a.buffer.staticStride>0) return a.buffer.staticStride;
        return a.buffer.shadow!=null ? (a.stride+3)&-4 : a.stride;
    }

    void init() {
        indices=gpu.buffer(INDEX_LIMIT*2,true);
        var idx=indices.mapped.asShortBuffer();
        for (int i=0;i<INDEX_LIMIT;i+=6) {
            idx.put((short)i).put((short)(i+1)).put((short)(i+2))
                    .put((short)i).put((short)(i+2)).put((short)(i+5));
        }
        gpu.cleanup.push(indices::free);
        try (var s=MemoryStack.stackPush()) {
            var desc=VkDescriptorSetLayoutBinding.calloc(12,s);
            for (int i=0;i<12;i++) desc.get(i).binding(i).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS)
                    .descriptorType(i<4 ? VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER : VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            var out=s.mallocLong(1);
            check(vkCreateDescriptorSetLayout(gpu.dev,VkDescriptorSetLayoutCreateInfo.calloc(s).sType$Default()
                    .flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR).pBindings(desc),null,out));
            set=out.get(0);
            check(vkCreatePipelineLayout(gpu.dev,VkPipelineLayoutCreateInfo.calloc(s).sType$Default().pSetLayouts(s.longs(set)),null,out));
            layout=out.get(0);
            gpu.cleanup.push(()->{
                vkDestroyPipelineLayout(gpu.dev,layout,null);
                vkDestroyDescriptorSetLayout(gpu.dev,set,null);
            });
        }
    }

    void drop(Program p) {
        pipelines.entrySet().removeIf(e->{
            if (p!=null && e.getKey().shader()!=p) return false;
            long handle=e.getValue();
            gpu.slot.retired.add(()->vkDestroyPipeline(gpu.dev,handle,null));
            return true;
        });
    }
    void close() { drop(null); }

    void begin(MemoryStack s,Target f) {
        if (gpu.rendering && f.rgba==gpu.color && f.z==gpu.depth) return;
        gpu.endPass();
        gpu.color=f.rgba;gpu.depth=f.z;
        Texture main=f.rgba!=null ? f.rgba : f.z;
        var info=VkRenderingInfo.calloc(s).sType$Default().layerCount(1);
        info.renderArea().extent().set(main.w,main.h);
        if (f.rgba!=null) {
            var color=VkRenderingAttachmentInfo.calloc(1,s);
            attach(f.rgba,color.get(0),VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            info.pColorAttachments(color);
        }
        if (f.z!=null) {
            var depth=VkRenderingAttachmentInfo.calloc(s);
            attach(f.z,depth,VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            info.pDepthAttachment(depth);
        }
        vkCmdBeginRendering(gpu.cmd,info);
        gpu.rendering=true;
    }

    void attach(Texture t,VkRenderingAttachmentInfo a,int layout) {
        if (t.layout==layout) gpu.barrier(t.id,t.aspect,0,1,layout,layout);
        else t.layout(layout);
        a.sType$Default().imageView(t.target).imageLayout(layout)
                .loadOp(VK_ATTACHMENT_LOAD_OP_LOAD).storeOp(VK_ATTACHMENT_STORE_OP_STORE);
    }

    boolean bounds(VkRect2D rect,Target f) {
        var image=f.rgba!=null?f.rgba:f.z;
        int x=0,y=0,w=image.w,h=image.h;
        if (scissors) {
            x=Math.max(0,clip[0]);y=Math.max(0,clip[1]);
            w=Math.min(w,clip[0]+clip[2])-x;
            h=Math.min(h,clip[1]+clip[3])-y;
        }
        if (w<=0 || h<=0) return false;
        rect.offset().set(x,y);rect.extent().set(w,h);
        return true;
    }

    void clear(int bits) {
        var f=targets.get(write);
        try (var s=MemoryStack.stackPush()) {
            var rect=VkClearRect.calloc(1,s);
            if (!bounds(rect.get(0).layerCount(1).rect(),f)) return;
            var clear=VkClearAttachment.calloc(2,s);
            int n=0;
            if ((bits&16384)!=0 && f.rgba!=null && mask!=0)
                clear.get(n++).aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).clearValue().color()
                        .float32(0,red).float32(1,green).float32(2,blue).float32(3,alpha);
            if ((bits&256)!=0 && f.z!=null && writeDepth)
                clear.get(n++).aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).clearValue().depthStencil().depth(clearZ);
            if (n==0) return;
            begin(s,f);
            vkCmdClearAttachments(gpu.cmd,clear.limit(n),rect);
        }
    }

    static int format(Attribute a) {
        if (!a.enabled) return VK_FORMAT_R32G32B32A32_SFLOAT;
        int n=a.width;
        if (a.type==5126) return VK_FORMAT_R32_SFLOAT+(n-1)*3;
        if (n==3) n=4;
        int base=switch(a.type) {
            case 5120 -> a.normalized?VK_FORMAT_R8_SNORM:VK_FORMAT_R8_SSCALED;
            case 5121 -> a.normalized?VK_FORMAT_R8_UNORM:VK_FORMAT_R8_USCALED;
            case 5122 -> a.normalized?VK_FORMAT_R16_SNORM:VK_FORMAT_R16_SSCALED;
            case 5123 -> a.normalized?VK_FORMAT_R16_UNORM:VK_FORMAT_R16_USCALED;
            default -> throw new IllegalStateException("vertex component type "+a.type);
        };
        return base+(n==1 ? 0 : n==2 ? 7 : a.type<=5121 ? 28 : 21);
    }

    private static int factor(int a) {
        return switch(a) {
            case 0,1 -> a;
            case 768,769,770,771,772,773,774,775,776 -> switch(a) {
                case 768 -> 2; case 769 -> 3; case 770 -> 6; case 771 -> 7;
                case 772 -> 8; case 773 -> 9; case 774 -> 4; case 775 -> 5; default -> 14;
            };
            default -> throw new IllegalStateException("blend factor "+a);
        };
    }

    private long build(MemoryStack s,Key key,Program p) {
        var stages=VkPipelineShaderStageCreateInfo.calloc(p.modules[2]==0?2:3,s);
        for (int i=0;i<stages.capacity();i++)
            stages.get(i).sType$Default().module(p.modules[i]).pName(s.UTF8("main"))
                    .stage(i==0?VK_SHADER_STAGE_VERTEX_BIT:i==1?VK_SHADER_STAGE_FRAGMENT_BIT:VK_SHADER_STAGE_GEOMETRY_BIT);
        int n=Integer.bitCount(p.attributes);
        var attribs=VkVertexInputAttributeDescription.calloc(n,s);
        var bindings=VkVertexInputBindingDescription.calloc(n,s);
        for (int i=0,j=0;i<8;i++) if ((p.attributes&(1<<i))!=0) {
            var a=input(i);
            bindings.get(j).binding(i).stride(a.enabled?stride(a):0)
                    .inputRate(a.enabled && a.divisor!=0?VK_VERTEX_INPUT_RATE_INSTANCE:VK_VERTEX_INPUT_RATE_VERTEX);
            attribs.get(j++).location(i).binding(i).format(p.terrain && i==1 ? VK_FORMAT_R32G32B32A32_UINT : format(a));
        }
        var vi=VkPipelineVertexInputStateCreateInfo.calloc(s).sType$Default()
                .pVertexBindingDescriptions(bindings).pVertexAttributeDescriptions(attribs);
        var clip=VkPipelineViewportDepthClipControlCreateInfoEXT.calloc(s).sType$Default().negativeOneToOne(true);
        var vp=VkPipelineViewportStateCreateInfo.calloc(s).sType$Default().pNext(clip).viewportCount(1).scissorCount(1);
        var raster=VkPipelineRasterizationStateCreateInfo.calloc(s).sType$Default().lineWidth(1)
                .frontFace(key.front==2305?VK_FRONT_FACE_CLOCKWISE:VK_FRONT_FACE_COUNTER_CLOCKWISE)
                .cullMode(key.face==0?VK_CULL_MODE_NONE:key.face==1029?VK_CULL_MODE_BACK_BIT:VK_CULL_MODE_FRONT_BIT)
                .depthBiasEnable(key.offset);
        var depth=VkPipelineDepthStencilStateCreateInfo.calloc(s).sType$Default()
                .depthTestEnable(key.compare>=0).depthWriteEnable(key.writeZ).depthCompareOp(Math.max(0,key.compare));
        var formats=VkPipelineRenderingCreateInfo.calloc(s).sType$Default().depthAttachmentFormat(key.depth);
        var blending=VkPipelineColorBlendStateCreateInfo.calloc(s).sType$Default();
        if (key.color!=0) {
            formats.pColorAttachmentFormats(s.ints(key.color));
            var colors=VkPipelineColorBlendAttachmentState.calloc(1,s);
            var c=colors.get(0).colorWriteMask(key.mask).blendEnable(key.src>=0);
            if (key.src>=0) c.srcColorBlendFactor(factor(key.src)).dstColorBlendFactor(factor(key.dst))
                    .srcAlphaBlendFactor(factor(key.src)).dstAlphaBlendFactor(factor(key.dst));
            blending.pAttachments(colors);
        }
        var info=VkGraphicsPipelineCreateInfo.calloc(1,s);
        info.get(0).sType$Default().pNext(formats).layout(layout).pStages(stages).pVertexInputState(vi)
                .pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(s).sType$Default().topology(key.mode))
                .pViewportState(vp).pRasterizationState(raster)
                .pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(s).sType$Default().rasterizationSamples(VK_SAMPLE_COUNT_1_BIT))
                .pDepthStencilState(depth).pColorBlendState(blending)
                .pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(s).sType$Default()
                        .pDynamicStates(s.ints(VK_DYNAMIC_STATE_VIEWPORT,VK_DYNAMIC_STATE_SCISSOR,VK_DYNAMIC_STATE_DEPTH_BIAS)));
        var handle=s.mallocLong(1);
        check(vkCreateGraphicsPipelines(gpu.dev,0,info,null,handle));
        pipelines.put(key,handle.get(0));
        created++;
        return handle.get(0);
    }

    private void descriptors(MemoryStack s,Program p,Target f) {
        int count=1+p.samplers;
        for (boolean b:p.blocks) if (b) count++;
        var writes=VkWriteDescriptorSet.calloc(count,s);
        int index=0;
        for (int i=0;i<4;i++) {
            if (i!=0 && !p.blocks[i-1]) continue;
            int size=p.bytes,off;
            if (i==0) {
                off=gpu.reserve(size,gpu.alignment);
                gpu.slot.arena.mapped.put(off,p.data,0,size);
            } else {
                int slot=p.bindings[i-1];
                Data b=blocks[slot];
                need(b!=null && b.shadow!=null,"unbound "+Program.BLOCKS[i-1]);
                size=blockSizes[slot];
                off=b.expose(blockAt[slot],size,0);
            }
            var descriptor=VkDescriptorBufferInfo.calloc(1,s);
            descriptor.get(0).set(gpu.slot.arena.id,off,size);
            writes.get(index++).sType$Default().dstBinding(i).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).pBufferInfo(descriptor);
        }
        for (int i=0;i<p.samplers;i++) {
            Texture image=images.get(textures[p.units[i]]);
            if (image==null || image.id==0 || image==f.rgba || image==f.z) image=white;
            image.layout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            var sample=VkDescriptorImageInfo.calloc(1,s);
            sample.get(0).set(image.sampler(),image.view,image.layout);
            writes.get(index++).sType$Default().dstBinding(4+i).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(sample);
        }
        vkCmdPushDescriptorSetKHR(gpu.cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,layout,0,writes);
    }

    void draw(int mode,int start,int count,int instances,IntBuffer starts,IntBuffer counts) {
        var p=programs.get(program);
        need(p!=null,"draw without shader");
        Target f=targets.get(write);
        if (viewport[2]<=0 || viewport[3]<=0) return;
        try (var s=MemoryStack.stackPush()) {
            var scissor=VkRect2D.calloc(1,s);
            if (!bounds(scissor.get(0),f)) return;
            long formats=0,strides=0;
            int required=16384;
            for (int i=0;i<8;i++) if ((p.attributes&(1<<i))!=0) {
                var a=input(i);
                formats|=(long)format(a)<<(i*8);
                if (a.enabled) {
                    if (a.buffer.staticStride<0) freeze(a.buffer,a.stride);
                    need(a.stride<128 && a.divisor<=1,"vertex layout");
                    strides|=(long)(stride(a)|a.divisor<<7)<<(i*8);
                    if (a.buffer.shadow!=null) required+=((a.buffer.size+a.stride-1)/a.stride)*stride(a)+16;
                }
            }
            int n=starts==null?0:starts.remaining();
            required+=n*20;
            if (required+gpu.slot.used>gpu.slot.arena.mapped.capacity()) gpu.sync();
            boolean depth=test && f.z!=null;
            var key=new Key(p,f.rgba==null?0:f.rgba.format,f.z==null?0:f.z.format,
                    mode>=3 ? mode-1 : mode,
                    cull?face:0,front,depth?compare-512:-1,depth && writeDepth,mask,blend?src:-1,blend?dst:-1,offset,formats,strides);
            var cached=pipelines.get(key);
            long pipeline=cached!=null?cached:build(s,key,p);
            descriptors(s,p,f);
            begin(s,f);
            if (pipeline!=gpu.lastPipeline) {
                vkCmdBindPipeline(gpu.cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,pipeline);
                gpu.lastPipeline=pipeline;
            }
            var vp=VkViewport.calloc(1,s);
            vp.get(0).set(viewport[0],viewport[1],viewport[2],viewport[3],0,1);
            vkCmdSetViewport(gpu.cmd,0,vp);
            vkCmdSetScissor(gpu.cmd,0,scissor);
            vkCmdSetDepthBias(gpu.cmd,constant,0,slope);
            var buf=s.mallocLong(1); var off=s.mallocLong(1);
            Data last=null;
            int mapped=0;
            for (int i=0;i<8;i++) if ((p.attributes&(1<<i))!=0) {
                var a=input(i);
                long id=gpu.slot.arena.id;
                int at=0;
                if (a.enabled) {
                    Data b=a.buffer;
                    if (b.shadow!=null) {
                        if (b!=last) {
                            mapped=b.expose(0,b.size,a.stride);
                            last=b;
                        }
                        at=mapped;
                    } else id=b.storage.id;
                    at+=a.offset;
                } else {
                    at=gpu.reserve(16,16);
                    for (int c=0;c<4;c++) gpu.slot.arena.mapped.putFloat(at+c*4,constants[i][c]);
                }
                vkCmdBindVertexBuffers(gpu.cmd,i,buf.put(0,id),off.put(0,at));
            }
            if (starts==null) vkCmdDraw(gpu.cmd,count,instances,start,0);
            else {
                boolean share=SHARE && p.terrain && mode==4 && input(0).buffer.pairs
                        && input(0).buffer.size>=1<<20;
                if (share) for (int i=0;i<n;i++) {
                    int vertices=counts.get(counts.position()+i);
                    if (vertices>INDEX_LIMIT || vertices%6!=0 || starts.get(starts.position()+i)%6!=0) {
                        share=false; break;
                    }
                }
                int step=share?20:16;
                int pos=gpu.reserve(n*step,16);
                ByteBuffer arena=gpu.slot.arena.mapped;
                for (int i=0;i<n;i++) {
                    int base=pos+i*step,firstVertex=starts.get(starts.position()+i);
                    arena.putInt(base,counts.get(counts.position()+i)).putInt(base+4,1);
                    if (share) arena.putInt(base+8,0).putInt(base+12,firstVertex).putInt(base+16,0);
                    else arena.putInt(base+8,firstVertex).putInt(base+12,0);
                }
                if (share) {
                    vkCmdBindIndexBuffer(gpu.cmd,indices.id,0,VK_INDEX_TYPE_UINT16);
                    vkCmdDrawIndexedIndirect(gpu.cmd,gpu.slot.arena.id,pos,n,step);
                    indexed++;
                } else vkCmdDrawIndirect(gpu.cmd,gpu.slot.arena.id,pos,n,step);
            }
            draws++;
            if (p.terrain && terrain++==0) {
                first=swap.presents;
                System.out.println("VULKAN_TERRAIN first="+first+" commands="+n);
            }
        }
    }
}
