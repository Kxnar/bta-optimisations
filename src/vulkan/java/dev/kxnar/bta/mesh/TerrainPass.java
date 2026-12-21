package dev.kxnar.bta.mesh;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import java.util.*;
import static org.lwjgl.vulkan.VK13.*;
import static org.lwjgl.util.shaderc.Shaderc.*;
import static dev.kxnar.bta.mesh.VulkanDevice.*;
import static org.lwjgl.opengl.GL45.*;

/** Native images and pipelines. All attachment copies and draws use the same
 * queue. Keep the bottom row at y=0 until final presentation. */
final class TerrainPass {
    static final int RGBA=VK_FORMAT_R8G8B8A8_UNORM, DEPTH=VK_FORMAT_D32_SFLOAT;
    final VulkanDevice v;
    final VkDevice device;
    final ArrayDeque<Runnable> cleanup=new ArrayDeque<>();
    final Map<State,Long> pipelines=new HashMap<>();
    final Image[] images=new Image[6];
    long layout,set,vs,fs,cs,compute;
    int width,height,end;

    record State(int face,int cull,int depth,boolean write,int mask,boolean blend,int src,int dst,int srcA,int dstA) {
        static State read(MemoryStack s) {
            var mask=s.malloc(4);
            glGetBooleanv(GL_COLOR_WRITEMASK,mask);
            int rgba=0;
            for (int i=0;i<4;i++) rgba|=mask.get(i)<<i;
            int face=glGetInteger(GL_FRONT_FACE)==GL_CCW ? VK_FRONT_FACE_CLOCKWISE : VK_FRONT_FACE_COUNTER_CLOCKWISE;
            int cull=!glIsEnabled(GL_CULL_FACE) ? VK_CULL_MODE_NONE :
                    glGetInteger(GL_CULL_FACE_MODE)==GL_BACK ? VK_CULL_MODE_BACK_BIT : VK_CULL_MODE_FRONT_BIT;
            int depth=glGetInteger(GL_DEPTH_FUNC)-GL_NEVER;
            boolean blend=glIsEnabled(GL_BLEND) && rgba!=0;
            if (blend && (glGetInteger(GL_BLEND_EQUATION_RGB)!=GL_FUNC_ADD || glGetInteger(GL_BLEND_EQUATION_ALPHA)!=GL_FUNC_ADD)) return null;
            var state=new State(face,cull,depth,glGetBoolean(GL_DEPTH_WRITEMASK),rgba,blend,
                    factor(GL_BLEND_SRC_RGB),factor(GL_BLEND_DST_RGB),factor(GL_BLEND_SRC_ALPHA),factor(GL_BLEND_DST_ALPHA));
            return blend && (state.src|state.dst|state.srcA|state.dstA)<0 ? null : state;
        }

        private static int factor(int which) {
            return switch(glGetInteger(which)) {
                case GL_ZERO -> VK_BLEND_FACTOR_ZERO;
                case GL_ONE -> VK_BLEND_FACTOR_ONE;
                case GL_SRC_ALPHA -> VK_BLEND_FACTOR_SRC_ALPHA;
                case GL_ONE_MINUS_SRC_ALPHA -> VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
                case GL_DST_ALPHA -> VK_BLEND_FACTOR_DST_ALPHA;
                case GL_ONE_MINUS_DST_ALPHA -> VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA;
                default -> -1;
            };
        }
    }

    record Image(long handle,long view,long sampler,int aspect,int w,int h,int levels,int offset,int texture) {}

    TerrainPass(VulkanDevice v) { this.v=v; device=v.device; }

    private long shader(MemoryStack s,long compiler,long options,String source,int type) {
        long result=shaderc_compile_into_spv(compiler,source,type,"terrain","main",options);
        require(result!=0,"shaderc result");
        try {
            require(shaderc_result_get_compilation_status(result)==shaderc_compilation_status_success,
                    shaderc_result_get_error_message(result));
            var out=s.mallocLong(1);
            check(vkCreateShaderModule(device,VkShaderModuleCreateInfo.calloc(s).sType$Default()
                    .pCode(shaderc_result_get_bytes(result)),null,out));
            long module=out.get(0);
            v.cleanup.push(()->vkDestroyShaderModule(device,module,null));
            return module;
        } finally { shaderc_result_release(result); }
    }

    void compile(MemoryStack s,String vertex,String fragment) {
        long compiler=shaderc_compiler_initialize(),options=shaderc_compile_options_initialize();
        try {
            require(compiler!=0 && options!=0,"shaderc");
            shaderc_compile_options_set_auto_map_locations(options,true);
            shaderc_compile_options_set_target_env(options,shaderc_target_env_vulkan,shaderc_env_version_vulkan_1_2);
            cs=shader(s,compiler,options,VulkanShaders.commands(),shaderc_compute_shader);
            vs=shader(s,compiler,options,vertex,shaderc_vertex_shader);
            fs=shader(s,compiler,options,fragment,shaderc_fragment_shader);
        } finally {
            shaderc_compile_options_release(options);
            shaderc_compiler_release(compiler);
        }
    }

    private long sampler(MemoryStack s,int id,int levels) {
        int min=glGetTextureParameteri(id,GL_TEXTURE_MIN_FILTER);
        boolean linear=min==GL_LINEAR || min==GL_LINEAR_MIPMAP_NEAREST || min==GL_LINEAR_MIPMAP_LINEAR;
        var info=VkSamplerCreateInfo.calloc(s).sType$Default()
                .minFilter(linear ? VK_FILTER_LINEAR : VK_FILTER_NEAREST)
                .magFilter(glGetTextureParameteri(id,GL_TEXTURE_MAG_FILTER)==GL_LINEAR ? VK_FILTER_LINEAR : VK_FILTER_NEAREST)
                .mipmapMode(min==GL_LINEAR_MIPMAP_LINEAR || min==GL_NEAREST_MIPMAP_LINEAR ?
                        VK_SAMPLER_MIPMAP_MODE_LINEAR : VK_SAMPLER_MIPMAP_MODE_NEAREST)
                .addressModeU(wrap(id,GL_TEXTURE_WRAP_S)).addressModeV(wrap(id,GL_TEXTURE_WRAP_T))
                .mipLodBias(glGetTextureParameterf(id,GL_TEXTURE_LOD_BIAS))
                .maxLod(min==GL_NEAREST || min==GL_LINEAR ? 0f : levels-1f);
        var out=s.mallocLong(1);
        check(vkCreateSampler(device,info,null,out));
        long sampler=out.get(0);
        cleanup.push(()->vkDestroySampler(device,sampler,null));
        return sampler;
    }

    private int wrap(int id,int axis) {
        return switch(glGetTextureParameteri(id,axis)) {
            case GL_REPEAT -> VK_SAMPLER_ADDRESS_MODE_REPEAT;
            case GL_CLAMP_TO_EDGE -> VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
            case GL_MIRRORED_REPEAT -> VK_SAMPLER_ADDRESS_MODE_MIRRORED_REPEAT;
            default -> throw new IllegalStateException("texture wrap");
        };
    }

    private Image image(MemoryStack s,int slot,int texture) {
        int w=width,h=height,levels=1;
        boolean depth=slot==5;
        if (texture!=0) {
            w=glGetTextureLevelParameteri(texture,0,GL_TEXTURE_WIDTH);
            h=glGetTextureLevelParameteri(texture,0,GL_TEXTURE_HEIGHT);
            require(w>0 && h>0 && glGetTextureParameteri(texture,GL_TEXTURE_BASE_LEVEL)==0,"atlas extent");
            int last=glGetTextureParameteri(texture,GL_TEXTURE_MAX_LEVEL);
            while (levels<=last && (Math.max(w,h)>>levels)>0 &&
                    glGetTextureLevelParameteri(texture,levels,GL_TEXTURE_WIDTH)>0) levels++;
        }
        int offset=end;
        for (int l=0;l<levels;l++) {
            long next=end+4L*Math.max(1,w>>l)*Math.max(1,h>>l);
            require(next<=SIZE,"image budget");
            end=(int)next;
        }
        int format=depth ? DEPTH : RGBA,aspect=depth ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
        var info=VkImageCreateInfo.calloc(s).sType$Default().imageType(VK_IMAGE_TYPE_2D).format(format)
                .mipLevels(levels).arrayLayers(1).samples(VK_SAMPLE_COUNT_1_BIT)
                .usage(VK_IMAGE_USAGE_TRANSFER_DST_BIT|(texture!=0 ? VK_IMAGE_USAGE_SAMPLED_BIT :
                        VK_IMAGE_USAGE_TRANSFER_SRC_BIT|(depth ? VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT : VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT)));
        info.extent().set(w,h,1);
        var out=s.mallocLong(1);
        check(vkCreateImage(device,info,null,out));
        long image=out.get(0);
        cleanup.push(()->vkDestroyImage(device,image,null));
        var req=VkMemoryRequirements.malloc(s);
        vkGetImageMemoryRequirements(device,image,req);
        long memory=v.allocate(s,req,0);
        var destroy=cleanup.pop();
        cleanup.push(()->vkFreeMemory(device,memory,null));
        cleanup.push(destroy);
        check(vkBindImageMemory(device,image,memory,0));
        var vi=VkImageViewCreateInfo.calloc(s).sType$Default().image(image).format(format).viewType(VK_IMAGE_VIEW_TYPE_2D);
        vi.subresourceRange().set(aspect,0,levels,0,1);
        check(vkCreateImageView(device,vi,null,out));
        long view=out.get(0);
        cleanup.push(()->vkDestroyImageView(device,view,null));
        return new Image(image,view,texture==0 ? 0 : sampler(s,texture,levels),aspect,w,h,levels,offset,texture);
    }

    void clear() {
        if (cleanup.isEmpty()) return;
        v.idle();
        while (!cleanup.isEmpty()) cleanup.pop().run();
        pipelines.clear();
    }

    boolean ensure(MemoryStack s,int w,int h,int[] textures) {
        boolean change=width!=w || height!=h;
        for (int i=0;i<4 && !change;i++) change=images[i].texture()!=textures[i];
        if (!change) return false;
        clear();
        width=w; height=h; end=PIXELS;
        images[4]=image(s,4,0);
        images[5]=image(s,5,0);
        for (int i=0;i<4;i++) images[i]=image(s,i,textures[i]);
        descriptors(s);
        System.out.println("VK_TARGET "+width+"x"+height+" depth=D32_SFLOAT atlas_bytes="+(end-PIXELS-8*w*h));
        return true;
    }

    private void descriptors(MemoryStack s) {
        var bindings=VkDescriptorSetLayoutBinding.calloc(10,s);
        var writes=VkWriteDescriptorSet.calloc(10,s);
        int[] offsets={MATRICES,FOG,PARAMS,0,INPUT,INDIRECT},ranges={256,32,256,64*M,INDIRECT-INPUT,M};
        for (int i=0;i<10;i++) {
            int type=i<4 ? VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER :
                    i>=7 ? VK_DESCRIPTOR_TYPE_STORAGE_BUFFER : VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC;
            bindings.get(i).binding(i).descriptorType(type).descriptorCount(1)
                    .stageFlags(i>=8 ? VK_SHADER_STAGE_COMPUTE_BIT : VK_SHADER_STAGE_VERTEX_BIT|VK_SHADER_STAGE_FRAGMENT_BIT);
            var entry=writes.get(i).sType$Default().dstBinding(i).descriptorType(type).descriptorCount(1);
            if (i<4) {
                var sampler=VkDescriptorImageInfo.calloc(1,s);
                sampler.get(0).set(images[i].sampler,images[i].view,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                entry.pImageInfo(sampler);
            } else {
                var b=VkDescriptorBufferInfo.calloc(1,s);
                b.get(0).set(v.buffer,offsets[i-4],ranges[i-4]);
                entry.pBufferInfo(b);
            }
        }
        var out=s.mallocLong(1);
        check(vkCreateDescriptorSetLayout(device,VkDescriptorSetLayoutCreateInfo.calloc(s).sType$Default().pBindings(bindings),null,out));
        long setLayout=out.get(0);
        cleanup.push(()->vkDestroyDescriptorSetLayout(device,setLayout,null));
        var sizes=VkDescriptorPoolSize.calloc(3,s);
        sizes.get(0).set(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,4);
        sizes.get(1).set(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC,3);
        sizes.get(2).set(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,3);
        check(vkCreateDescriptorPool(device,VkDescriptorPoolCreateInfo.calloc(s).sType$Default().maxSets(1).pPoolSizes(sizes),null,out));
        long pool=out.get(0);
        cleanup.push(()->vkDestroyDescriptorPool(device,pool,null));
        check(vkAllocateDescriptorSets(device,VkDescriptorSetAllocateInfo.calloc(s).sType$Default()
                .descriptorPool(pool).pSetLayouts(s.longs(setLayout)),out));
        set=out.get(0);
        for (int i=0;i<10;i++) writes.get(i).dstSet(set);
        vkUpdateDescriptorSets(device,writes,null);
        var push=VkPushConstantRange.calloc(1,s);
        push.get(0).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).offset(0).size(128);
        check(vkCreatePipelineLayout(device,VkPipelineLayoutCreateInfo.calloc(s).sType$Default()
                .pPushConstantRanges(push).pSetLayouts(s.longs(setLayout)),null,out));
        layout=out.get(0);
        cleanup.push(()->vkDestroyPipelineLayout(device,layout,null));
        var ci=VkComputePipelineCreateInfo.calloc(1,s);
        ci.get(0).sType$Default().layout(layout).stage().sType$Default().module(cs)
                .stage(VK_SHADER_STAGE_COMPUTE_BIT).pName(s.UTF8("main"));
        check(vkCreateComputePipelines(device,0,ci,null,out));
        compute=out.get(0);
        cleanup.push(()->vkDestroyPipeline(device,compute,null));
    }

    private long pipeline(MemoryStack s,State state) {
        var existing=pipelines.get(state);
        if (existing!=null) return existing;
        var stages=VkPipelineShaderStageCreateInfo.calloc(2,s);
        stages.get(0).sType$Default().module(vs).stage(VK_SHADER_STAGE_VERTEX_BIT).pName(s.UTF8("main"));
        stages.get(1).sType$Default().module(fs).stage(VK_SHADER_STAGE_FRAGMENT_BIT).pName(s.UTF8("main"));
        var viewport=VkViewport.calloc(1,s);
        viewport.get(0).set(0,0,width,height,0,1);
        var rect=VkRect2D.calloc(1,s);
        rect.get(0).extent().set(width,height);
        var clip=VkPipelineViewportDepthClipControlCreateInfoEXT.calloc(s).sType$Default().negativeOneToOne(true);
        var views=VkPipelineViewportStateCreateInfo.calloc(s).sType$Default().pNext(clip).pViewports(viewport).pScissors(rect);
        var colors=VkPipelineColorBlendAttachmentState.calloc(1,s);
        var blend=colors.get(0).colorWriteMask(state.mask).blendEnable(state.blend);
        if (state.blend) blend.srcColorBlendFactor(state.src).dstColorBlendFactor(state.dst)
                .srcAlphaBlendFactor(state.srcA).dstAlphaBlendFactor(state.dstA);
        var formats=VkPipelineRenderingCreateInfo.calloc(s).sType$Default().pColorAttachmentFormats(s.ints(RGBA)).depthAttachmentFormat(DEPTH);
        var p=VkGraphicsPipelineCreateInfo.calloc(1,s);
        p.get(0).sType$Default().pNext(formats).layout(layout).pStages(stages)
                .pVertexInputState(VkPipelineVertexInputStateCreateInfo.calloc(s).sType$Default())
                .pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(s).sType$Default().topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST))
                .pViewportState(views)
                .pRasterizationState(VkPipelineRasterizationStateCreateInfo.calloc(s).sType$Default().lineWidth(1)
                    .frontFace(state.face).cullMode(state.cull))
                .pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(s).sType$Default().rasterizationSamples(VK_SAMPLE_COUNT_1_BIT))
                .pDepthStencilState(VkPipelineDepthStencilStateCreateInfo.calloc(s).sType$Default()
                    .depthTestEnable(true).depthWriteEnable(state.write).depthCompareOp(state.depth))
                .pColorBlendState(VkPipelineColorBlendStateCreateInfo.calloc(s).sType$Default().pAttachments(colors));
        var out=s.mallocLong(1);
        check(vkCreateGraphicsPipelines(device,0,p,null,out));
        long handle=out.get(0);
        cleanup.push(()->vkDestroyPipeline(device,handle,null));
        pipelines.put(state,handle);
        System.out.println("VK_PIPELINE "+state);
        return handle;
    }

    static void barrier(MemoryStack s,VkCommandBuffer cmd,long image,int aspect,int levels,int old,int layout) {
        var b=VkImageMemoryBarrier.calloc(1,s);
        var e=b.get(0).sType$Default().image(image).oldLayout(old).newLayout(layout)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .srcAccessMask(old==VK_IMAGE_LAYOUT_UNDEFINED ? 0 : VK_ACCESS_MEMORY_WRITE_BIT|VK_ACCESS_MEMORY_READ_BIT)
                .dstAccessMask(VK_ACCESS_MEMORY_WRITE_BIT|VK_ACCESS_MEMORY_READ_BIT);
        e.subresourceRange().set(aspect,0,levels,0,1);
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,0,null,null,b);
    }

    static VkBufferImageCopy.Buffer region(MemoryStack s,int offset,int aspect,int levels,int w,int h) {
        var copies=VkBufferImageCopy.calloc(levels,s);
        for (int l=0;l<levels;l++) {
            var c=copies.get(l).bufferOffset(offset);
            c.imageSubresource().set(aspect,l,0,1);
            c.imageExtent().set(w,h,1);
            offset+=w*h*4;
            w=Math.max(1,w>>1); h=Math.max(1,h>>1);
        }
        return copies;
    }

    static final int STRIDE=1024;
    static final int MAX=128;
    private final long[] handles=new long[MAX];
    private final int[] counts=new int[MAX],offsets=new int[MAX];
    private final boolean[] indexed=new boolean[MAX];
    private final java.nio.ByteBuffer pushes=org.lwjgl.BufferUtils.createByteBuffer(128*MAX);
    int pending,bytes,inputs;
    long dispatches;

    void record(MemoryStack s,State state,int count,boolean useIndex,LiveTerrain.Cull cull) {
        pushes.clear().position(pending*128);
        pushes.putInt(count).putInt(useIndex ? 1 : 0).putInt(cull.flags).putInt(inputs/16);
        pushes.putFloat(cull.x).putFloat(cull.y).putFloat(cull.z).putInt(bytes/4);
        for (float f:cull.planes) pushes.putFloat(f);
        inputs+=count*16;
        handles[pending]=pipeline(s,state);
        counts[pending]=count;
        offsets[pending]=INDIRECT+bytes;
        indexed[pending]=useIndex;
        bytes+=count*(useIndex ? 20 : 16);
        pending++;
    }

    void draw(MemoryStack s,int refresh) {
        v.begin(s);
        var cmd=v.cmd;
        vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,compute);
        vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,layout,0,s.longs(set),s.ints(0,0,0));
        for (int i=0;i<pending;i++) {
            pushes.clear().position(i*128).limit((i+1)*128);
            vkCmdPushConstants(cmd,layout,VK_SHADER_STAGE_COMPUTE_BIT,0,pushes);
            vkCmdDispatch(cmd,(counts[i]+63)/64,1,1);
            dispatches++;
        }
        var visible=VkMemoryBarrier.calloc(1,s);
        visible.get(0).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_INDIRECT_COMMAND_READ_BIT);
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT,0,visible,null,null);
        var color=VkRenderingAttachmentInfo.calloc(1,s);
        var depth=VkRenderingAttachmentInfo.calloc(s);
        for (int i=0;i<6;i++) {
            if (i<4 && (refresh&(1<<i))==0) continue;
            var img=images[i];
            int layout=i<4 ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL :
                    i==4 ? VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL : VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
            barrier(s,cmd,img.handle,img.aspect,img.levels,VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            vkCmdCopyBufferToImage(cmd,v.buffer,img.handle,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    region(s,img.offset,img.aspect,img.levels,img.w,img.h));
            barrier(s,cmd,img.handle,img.aspect,img.levels,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,layout);
            if (i>=4) (i==4 ? color.get(0) : depth).sType$Default().imageView(img.view).imageLayout(layout)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_LOAD).storeOp(VK_ATTACHMENT_STORE_OP_STORE);
        }
        var info=VkRenderingInfo.calloc(s).sType$Default().layerCount(1).pColorAttachments(color).pDepthAttachment(depth);
        info.renderArea().extent().set(width,height);
        vkCmdBeginRendering(cmd,info);
        var sets=s.longs(set);
        var dynamic=s.mallocInt(3);
        vkCmdBindIndexBuffer(cmd,v.buffer,INDICES,VK_INDEX_TYPE_UINT16);
        for (int i=0;i<pending;i++) {
            if (i==0 || handles[i]!=handles[i-1]) vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,handles[i]);
            int shift=i*STRIDE;
            dynamic.put(0,shift).put(1,shift).put(2,shift);
            vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,layout,0,sets,dynamic);
            if (indexed[i]) vkCmdDrawIndexedIndirect(cmd,v.buffer,offsets[i],counts[i],20);
            else vkCmdDrawIndirect(cmd,v.buffer,offsets[i],counts[i],16);
        }
        vkCmdEndRendering(cmd);
        for (int i=4;i<6;i++) {
            var img=images[i];
            barrier(s,cmd,img.handle,img.aspect,1,i==4 ? color.get(0).imageLayout() : depth.imageLayout(),VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            vkCmdCopyImageToBuffer(cmd,img.handle,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,v.buffer,
                    region(s,img.offset,img.aspect,1,width,height));
        }
        v.send(s,0);
        pending=bytes=inputs=0;
    }
}
