package dev.kxnar.bta.vk;

import java.nio.*;
import java.util.*;
import org.lwjgl.system.*;
import org.lwjgl.vulkan.*;
import dev.kxnar.bta.mesh.TerrainPackets;
import static org.lwjgl.vulkan.VK13.*;
import static org.lwjgl.vulkan.KHRPushDescriptor.*;
import static dev.kxnar.bta.vk.Device.*;
import static dev.kxnar.bta.vk.Commands.*;

/** Pipelines keyed by the linked stages, target formats, vertex layout and
 * fixed-function state. Geometry, descriptors and constants live in frame order. */
final class Pipeline {
    final ScenePackets stream=new ScenePackets();
    private static final boolean SCENE=ScenePackets.ENABLED;
    private final int[] ranges=new int[4];
    final DrawCommands commands=new DrawCommands();
    final Map<String,Long> categories=new TreeMap<>();
    long set,layout,created,indexed;
    static final int INDEX_LIMIT=65532;
    Device.Buffer indices;
    static final boolean SHARE=!Boolean.getBoolean("btaopt.directArrays");
    record Key(Program shader,int color,int depth,int mode,int face,int front,int compare,boolean writeZ,
               int mask,int src,int dst,boolean offset,long formats,long strides,boolean table,boolean neutral,long fields) {}
    // A linked program normally alternates among very few pipelines.
    // Keep the exact keys with their handles. Hits no longer construct a
    // query key, hash it, or box a handle. The lifetime map owns deletion.
    static final class Variant {
        final Key key;
        final long handle;
        Variant next;
        Variant(Key key,long handle,Variant next) {
            this.key=key;
            this.handle=handle;
            this.next=next;
        }
    }

    long interleaved,constantHits,variantHits;
    private static final boolean FIELDS=!Boolean.getBoolean("btaopt.disable.interleaved");
    private final int[] constantAt=new int[8];
    private final int[] constantBits=new int[32];

    // Identical disabled attributes (typically the live lightmap index) can
    // point at the same immutable range until this submission's fence.
    private int constant(int i) {
        float[] values=constants[i];
        int at=i*4;
        if (constantAt[i]>=0 && constantBits[at]==Float.floatToRawIntBits(values[0])
                && constantBits[at+1]==Float.floatToRawIntBits(values[1])
                && constantBits[at+2]==Float.floatToRawIntBits(values[2])
                && constantBits[at+3]==Float.floatToRawIntBits(values[3])) {
            constantHits++;
            return constantAt[i];
        }
        int dest=constantAt[i]=gpu.reserve(16,16);
        for (int c=0;c<4;c++)
            gpu.slot.arena.mapped.putInt(dest+c*4,constantBits[at+c]=Float.floatToRawIntBits(values[c]));
        return dest;
    }
    final Map<Key,Long> pipelines=new HashMap<>();
    // All programs share a compatible push descriptor layout. Keep bindings
    // only inside one command buffer. Retired handles cannot be reused in it.
    private long serial=-1,packetBuffer;
    private final long[] samplerIds=new long[8],views=new long[8],vertices=new long[8];
    private final int[] uniformOffsets=new int[4],vertexOffsets=new int[8],lastViewport=new int[4];
    private int left,bottom,width,height,flip;
    private float biasSlope,biasUnits;
    private boolean indexedBound;
    private static final boolean BATCH=Boolean.getBoolean("btaopt.immediate");
    long mergedDraws,tableDraws,countDraws;
    private int pending,base,recordSize,bindings;
    private final int[] offsets=new int[8];
    // Marshaling scratch is read synchronously by vkCmd*. It never backs
    // submitted data, and there is just one command recording owner.
    private final LongBuffer bindIds=MemoryUtil.memAllocLong(8),bindAt=MemoryUtil.memAllocLong(8);
    private final VkRect2D.Buffer clipRect=VkRect2D.calloc(1);
    private final VkWriteDescriptorSet.Buffer pendingWrites=VkWriteDescriptorSet.calloc(13);
    private final VkDescriptorBufferInfo.Buffer[] bufferInfo=new VkDescriptorBufferInfo.Buffer[5];
    private final VkDescriptorImageInfo.Buffer[] imageInfo=new VkDescriptorImageInfo.Buffer[8];

    // Only triangle lists with one interleaved stream and no vertex, draw or
    // primitive ID observations. The first draw already has immutable input.
    // Any intervening GPU state change, pass end, clear or other draw flushes.
    private int layout(Program p,int count) {
        if (count<=0 || count%3!=0 || p.terrain || p.vertexIdentity || p.modules[2]!=0
                || (p.attributes&~255)!=0 || (p.attributes&1)==0 || (p.attributes&(p.attributes+1))!=0) return 0;
        var first=input(0);
        if (!first.enabled || first.buffer.shadow==null || first.stride<=0
                || (long)count*first.stride!=first.buffer.size) return 0;
        int size=stride(first);
        for (int i=0;i<Integer.bitCount(p.attributes);i++) {
            var a=input(i);
            if (!a.enabled || a.buffer!=first.buffer || a.stride!=first.stride
                    || a.divisor!=0 || a.offset<0 || a.offset>=size) return 0;
        }
        return size;
    }

    private boolean append(int size,int count) {
        if (size!=recordSize || count>4096/size-pending) return false;
        for (int i=0;i<bindings;i++) if (input(i).offset!=offsets[i]) return false;
        int bytes=size*(pending+count);
        if (gpu.slot.used+bytes+16>gpu.slot.arena.size) return false;
        var a=input(0);
        int next=a.buffer.expose(0,a.buffer.size,a.stride);
        if (gpu.slot.used+bytes+16>gpu.slot.arena.size) return false;
        int dest=gpu.reserve(bytes,16);
        var mapped=gpu.slot.arena.mapped;
        // MemoryUtil.memCopy permits two disjoint regions of the same allocation.
        long address=MemoryUtil.memAddress(mapped,0);
        MemoryUtil.memCopy(address+base,address+dest,(long)pending*size);
        MemoryUtil.memCopy(address+next,address+dest+(long)pending*size,(long)count*size);
        base=dest;
        pending+=count;
        mergedDraws++;
        return true;
    }

    void flush() {
        if (pending==0) return;
        if (base+offsets[0]!=vertexOffsets[0]) try (var s=MemoryStack.stackPush()) {
            var buffers=s.mallocLong(bindings);
            var starts=s.mallocLong(bindings);
            for (int i=0;i<bindings;i++) {
                buffers.put(i,gpu.slot.arena.id);
                starts.put(i,vertexOffsets[i]=base+offsets[i]);
            }
            vkCmdBindVertexBuffers(gpu.cmd,0,buffers,starts);
        }
        vkCmdDraw(gpu.cmd,pending,1,0,0);
        pending=0;
    }

    private void resetBindings() {
        serial=gpu.sent;
        Arrays.fill(views,0);
        Arrays.fill(vertices,0);
        Arrays.fill(uniformOffsets,-1);
        Arrays.fill(constantAt,-1);
        lastViewport[2]=width=-1;
        flip=-1;
        biasSlope=Float.NaN;
        indexedBound=false;
        packetBuffer=0;
    }
    private static int stride(Attribute a) {
        if (a.buffer.staticStride>0) return a.buffer.staticStride;
        return a.buffer.shadow!=null ? (a.stride+3)&-4 : a.stride;
    }

    void init() {
        for (int i=0;i<bufferInfo.length;i++) bufferInfo[i]=VkDescriptorBufferInfo.calloc(1);
        for (int i=0;i<imageInfo.length;i++) imageInfo[i]=VkDescriptorImageInfo.calloc(1);
        gpu.cleanup.push(()->{
            MemoryUtil.memFree(bindIds); MemoryUtil.memFree(bindAt);
            clipRect.free(); pendingWrites.free();
            for (var b:bufferInfo) b.free();
            for (var b:imageInfo) b.free();
        });
        stream.init();
        commands.init();
        indices=gpu.buffer(INDEX_LIMIT*2,true);
        var idx=indices.mapped.asShortBuffer();
        for (int i=0;i<INDEX_LIMIT;i+=6) {
            idx.put((short)i).put((short)(i+1)).put((short)(i+2))
                    .put((short)i).put((short)(i+2)).put((short)(i+5));
        }
        gpu.cleanup.push(indices::free);
        try (var s=MemoryStack.stackPush()) {
            var desc=VkDescriptorSetLayoutBinding.calloc(TerrainPackets.ENABLED?13:12,s);
            if (TerrainPackets.ENABLED) desc.get(12).binding(12).descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_VERTEX_BIT).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
            for (int i=0;i<12;i++) desc.get(i).binding(i).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS)
                    .descriptorType(i<4 ? VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER : VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            var out=s.mallocLong(1);
            check(vkCreateDescriptorSetLayout(gpu.dev,VkDescriptorSetLayoutCreateInfo.calloc(s).sType$Default()
                    .flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR).pBindings(desc),null,out));
            set=out.get(0);
            var create=VkPipelineLayoutCreateInfo.calloc(s).sType$Default().pSetLayouts(s.longs(set));
            if (Swapchain.DIRECT) {
                var range=VkPushConstantRange.calloc(1,s);
                range.get(0).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT).size(4);
                create.pPushConstantRanges(range);
            }
            check(vkCreatePipelineLayout(gpu.dev,create,null,out));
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
            e.getKey().shader().variants=null;
            long handle=e.getValue();
            gpu.slot.retired.add(()->vkDestroyPipeline(gpu.dev,handle,null));
            return true;
        });
    }
    void close() { drop(null); }

    private boolean active(Target f) {
        return gpu.rendering && f.rgba==gpu.color && f.z==gpu.depth;
    }

    void begin(MemoryStack s,Target f,int clear) {
        if (active(f)) return;
        gpu.endPass();
        gpu.color=f.rgba;gpu.depth=f.z;
        Texture main=f.rgba!=null ? f.rgba : f.z;
        var info=VkRenderingInfo.calloc(s).sType$Default().layerCount(1);
        info.renderArea().extent().set(main.w,main.h);
        if (f.rgba!=null) {
            var color=VkRenderingAttachmentInfo.calloc(1,s);
            attach(f.rgba,color.get(0),VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            if ((clear&16384)!=0) color.get(0).loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).clearValue().color()
                    .float32(0,red).float32(1,green).float32(2,blue).float32(3,alpha);
            info.pColorAttachments(color);
        }
        if (f.z!=null) {
            var depth=VkRenderingAttachmentInfo.calloc(s);
            attach(f.z,depth,VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            if ((clear&256)!=0) depth.loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).clearValue().depthStencil().depth(clearZ);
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
        rect.offset().set(x,image.surface?image.h-h-y:y);rect.extent().set(w,h);
        return true;
    }

    void clear(int bits) {
        var f=target(write);
        if (!writeDepth || f.z==null) bits&=~256;
        if (mask==0 || f.rgba==null) bits&=~16384;
        if ((bits&(16384|256))==0) return;
        try (var s=MemoryStack.stackPush()) {
            if (!scissors && !active(f)) {
                begin(s,f,bits);
                return;
            }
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
            begin(s,f,0);
            flush();
            if (SCENE) stream.drain();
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
            stages.get(i).sType$Default().module(i==0 && key.table?p.tableModule:
                    i==1 && key.neutral?p.neutral.module:p.modules[i]).pName(s.UTF8("main"))
                    .stage(i==0?VK_SHADER_STAGE_VERTEX_BIT:i==1?VK_SHADER_STAGE_FRAGMENT_BIT:VK_SHADER_STAGE_GEOMETRY_BIT);
        int n=key.table?0:Integer.bitCount(p.attributes);
        var attribs=VkVertexInputAttributeDescription.calloc(n,s);
        var bindings=VkVertexInputBindingDescription.calloc(n,s);
        int streams=0,binding=0;
        for (int i=0,j=0;j<n && i<8;i++) if ((p.attributes&(1<<i))!=0) {
            var a=input(i);
            int delta=(int)(key.fields>>>(i*8))&255;
            if (delta==0) {
                binding=i;
                bindings.get(streams++).binding(i).stride(a.enabled?stride(a):0)
                        .inputRate(a.enabled && a.divisor!=0?VK_VERTEX_INPUT_RATE_INSTANCE:VK_VERTEX_INPUT_RATE_VERTEX);
            }
            attribs.get(j++).location(i).binding(binding).offset(delta)
                    .format(p.terrain && i==1 ? VK_FORMAT_R32G32B32A32_UINT : format(a));
        }
        bindings.limit(streams);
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
        boolean packets=TerrainPackets.ENABLED && p.terrain;
        var writes=pendingWrites.clear();
        int index=0,changed=0;
        for (int i=0;i<4;i++) {
            if (i!=0 && !p.blocks[i-1]) continue;
            int size=p.bytes,off;
            if (i==0) {
                off=p.parameters();
            } else {
                int slot=p.bindings[i-1];
                Data b=blocks[slot];
                if (b==null || b.shadow==null) throw new IllegalStateException("unbound "+Program.BLOCKS[i-1]);
                size=blockSizes[slot];
                off=b.expose(blockAt[slot],size,0);
            }
            // Allocations are immutable and uniquely identified by offset
            // until the slot is submitted. A changed size gets a new offset.
            if (uniformOffsets[i]==off && ranges[i]==size) continue;
            ranges[i]=size;
            uniformOffsets[i]=off;
            if (SCENE) { changed|=1<<i; continue; }
            var descriptor=bufferInfo[i];
            descriptor.get(0).set(gpu.slot.arena.id,off,size);
            var next=writes.get(index++);
            next.clear();
            next.sType$Default().dstBinding(i).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).pBufferInfo(descriptor);
        }
        for (int i=0;i<p.samplers;i++) {
            Texture image=images.get(textures[p.units[i]]);
            if (image==null || image.id==0 || image==f.rgba || image==f.z) image=white;
            image.layout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            long sampler=image.sampler();
            if (samplerIds[i]==sampler && views[i]==image.view) continue;
            views[i]=image.view;
            samplerIds[i]=sampler;
            if (SCENE) { changed|=16<<i; continue; }
            var sample=imageInfo[i];
            sample.get(0).set(sampler,image.view,image.layout);
            var next=writes.get(index++);
            next.clear();
            next.sType$Default().dstBinding(4+i).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(sample);
        }
        if (packets) {
            var b=input(0).buffer;
            long id=b.storage==null ? gpu.slot.arena.id : b.storage.id;
            if (packetBuffer!=id) {
                packetBuffer=id;
                need(b.storage==null || b.size<=Integer.toUnsignedLong(gpu.storageLimit),"terrain storage range too large");
                if (SCENE) changed|=1<<12;
                else {
                var storage=bufferInfo[4];
                storage.get(0).set(id,0,VK_WHOLE_SIZE);
                var next=writes.get(index++);
                next.clear();
                next.sType$Default().dstBinding(12).descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(storage);
                }
            }
        }
        if (changed!=0) stream.descriptors(changed,uniformOffsets,ranges,views,samplerIds,packetBuffer);
        if (index>0) {
            flush();
            vkCmdPushDescriptorSetKHR(gpu.cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,layout,0,writes.limit(index));
        }
    }

    private void dynamicState(MemoryStack s,VkRect2D.Buffer scissor,int surfaceHeight) {
        if (flip!=surfaceHeight || !Arrays.equals(lastViewport,viewport)) {
            boolean origin=Swapchain.DIRECT && flip!=surfaceHeight;
            if (SCENE) stream.viewport(viewport,surfaceHeight,origin);
            else {
                var vp=VkViewport.malloc(1,s);
                vp.get(0).set(viewport[0],surfaceHeight>0?surfaceHeight-viewport[1]:viewport[1],
                        viewport[2],surfaceHeight>0?-viewport[3]:viewport[3],0,1);
                flush();
                vkCmdSetViewport(gpu.cmd,0,vp);
                if (origin) vkCmdPushConstants(gpu.cmd,layout,VK_SHADER_STAGE_FRAGMENT_BIT,0,s.floats(surfaceHeight));
            }
            System.arraycopy(viewport,0,lastViewport,0,4);
            flip=surfaceHeight;
        }
        var rect=scissor.get(0);
        int x=rect.offset().x(),y=rect.offset().y(),w=rect.extent().width(),h=rect.extent().height();
        if (width!=w || height!=h || left!=x || bottom!=y) {
            flush();
            if (SCENE) stream.scissor(x,y,w,h);
            else vkCmdSetScissor(gpu.cmd,0,scissor);
            left=x;bottom=y;width=w;height=h;
        }
        if (biasUnits!=constant || biasSlope!=slope) {
            flush();
            if (SCENE) stream.bias(constant,slope);
            else vkCmdSetDepthBias(gpu.cmd,constant,0,slope);
            biasUnits=constant;biasSlope=slope;
        }
    }

    long layoutHits,layoutMisses;

    // A buffer can be orphaned or frozen without another attribute-pointer
    // call. Validate the effective stride and charge the live size every time.
    private int inputs(Mesh m,Program p) {
        if (!m.valid || m.attributes!=p.attributes || m.terrain!=p.terrain) return describe(m,p);
        int required=0;
        for (int mask=m.sources;mask!=0;mask&=mask-1) {
            int i=Integer.numberOfTrailingZeros(mask);
            Attribute a=m.input[i];
            if (!a.enabled) continue;
            Data b=a.buffer;
            if (b.staticStride<0 || stride(a)!=((m.strides>>>(i*8))&127)) return describe(m,p);
            if (b.shadow!=null) required+=((b.size+a.stride-1)/a.stride)*stride(a)+16;
        }
        layoutHits++;
        return required;
    }

    private int describe(Mesh m,Program p) {
        long formats=0,strides=0,fields=0;
        Attribute base=null;
        int required=0,sources=p.attributes&255;
        m.valid=false;
        for (int i=0;i<8;i++) if ((p.attributes&(1<<i))!=0) {
            Attribute a=m.input[i];
            formats|=(long)format(a)<<(i*8);
            if (!a.enabled) { base=null; continue; }
            if (a.buffer.staticStride<0) freeze(a.buffer,a.stride);
            need(a.stride<128 && a.divisor<=1,"vertex layout");
            int step=stride(a);
            strides|=(long)(step|a.divisor<<7)<<(i*8);
            int delta=base==null?0:a.offset-base.offset;
            if (FIELDS && !p.terrain && !BATCH && delta>0 && delta<step
                    && a.buffer==base.buffer && a.stride==base.stride && a.divisor==base.divisor) {
                fields|=(long)delta<<(i*8);
                sources&=~(1<<i);
            } else {
                base=a;
                if (a.buffer.shadow!=null) required+=((a.buffer.size+a.stride-1)/a.stride)*step+16;
            }
        }
        m.formats=formats;
        m.strides=strides;
        m.fields=fields;
        m.sources=sources;
        m.attributes=p.attributes;
        m.terrain=p.terrain;
        m.valid=true;
        layoutMisses++;
        return required;
    }

    private int bind(Mesh mesh) {
        // Bind adjacent changed attributes in one native call. Preserve
        // gaps: disabled locations may retain bindings from another VAO.
        var buf=bindIds.clear(); var off=bindAt.clear();
        int changed=0;
        Data last=null;
        int mapped=0;
        if (mesh.fields!=0) interleaved++;
        for (int mask=mesh.sources;mask!=0;mask&=mask-1) {
            int i=Integer.numberOfTrailingZeros(mask);
            var a=mesh.input[i];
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
                at=constant(i);
            }
            if (vertices[i]!=id || vertexOffsets[i]!=at) {
                changed|=1<<i;
                if (!SCENE) { buf.put(i,id); off.put(i,at); }
                vertices[i]=id;
                vertexOffsets[i]=at;
            }
        }
        while (changed!=0) {
            int first=Integer.numberOfTrailingZeros(changed);
            int end=first+Integer.numberOfTrailingZeros(~(changed>>>first));
            if (SCENE) stream.vertices(first,end,vertices,vertexOffsets);
            else vkCmdBindVertexBuffers(gpu.cmd,first,buf.limit(end).position(first),off.limit(end).position(first));
            changed&=-1<<end;
        }
        return mapped;
    }

    void draw(int mode,int start,int count,int instances,IntBuffer starts,IntBuffer counts) {
        var p=programs.get(program);
        need(p!=null,"draw without shader");
        Target f=target(write);
        int surfaceHeight=f.rgba!=null && f.rgba.surface?f.rgba.h:0;
        if (viewport[2]<=0 || viewport[3]<=0) return;
        try (var s=MemoryStack.stackPush()) {
            var scissor=clipRect;
            if (!bounds(scissor.get(0),f)) return;
            Mesh mesh=meshes.get(array);
            int required=p.bytes+4*gpu.alignment+256+inputs(mesh,p);
            for (int i=0;i<p.blocks.length;i++) if (p.blocks[i]) required+=blockSizes[p.bindings[i]];
            long formats=mesh.formats,strides=mesh.strides,fields=mesh.fields;
            int n=starts==null?0:starts.remaining();
            required+=n==0?0:DrawCommands.budget(f,n);
            need(required<=gpu.slot.arena.mapped.capacity()-Device.START,"draw exceeds upload ring");
            if (required+gpu.slot.used>gpu.slot.arena.mapped.capacity()) gpu.flushUploads();
            if (gpu.sent!=serial) resetBindings();
            boolean share=n>0 && SHARE && p.terrain && mode==4 && input(0).buffer.pairs
                    && input(0).buffer.size>=1<<20;
            if (share) for (int i=0;i<n;i++) {
                int size=counts.get(counts.position()+i);
                if (size>INDEX_LIMIT || size%6!=0 || starts.get(starts.position()+i)%6!=0) {
                    share=false; break;
                }
            }
            var packets=TerrainPackets.ENABLED && p.terrain ? input(0).buffer.packets : null;
            int indirect=share && packets!=null ? commands.prepare(s,p,f,starts,counts,packets) : -1;
            boolean table=indirect>=0 && commands.table && p.tableModule!=0;
            if (table) tableDraws++;
            boolean depth=test && f.z!=null;
            int color=f.rgba==null?0:f.rgba.format, depthFormat=f.z==null?0:f.z.format;
            int topology=mode>=3?mode-1:mode, culling=cull?face:0, winding=surfaceHeight==0?front:front^1;
            int depthTest=depth?compare-512:-1,from=blend?src:-1,to=blend?dst:-1;
            boolean writeZ=depth && writeDepth;
            boolean neutral=p.neutral!=null && p.neutral.enabled(p.data);
            Variant hit=p.variants,prior=null;
            while (hit!=null) {
                var key=hit.key;
                if (key.color==color && key.depth==depthFormat && key.mode==topology &&
                        key.face==culling && key.front==winding && key.compare==depthTest && key.writeZ==writeZ &&
                        key.mask==mask && key.src==from && key.dst==to && key.offset==offset &&
                        key.formats==formats && key.strides==strides && key.table==table &&
                        key.neutral==neutral && key.fields==fields) break;
                prior=hit;
                hit=hit.next;
            }
            if (hit==null) {
                var key=new Key(p,color,depthFormat,topology,culling,winding,depthTest,writeZ,mask,from,to,offset,
                        formats,strides,table,neutral,fields);
                p.variants=hit=new Variant(key,build(s,key,p),p.variants);
            } else if (prior!=null) {
                variantHits++;
                prior.next=hit.next;
                hit.next=p.variants;
                p.variants=hit;
            }
            long pipeline=hit.handle;
            descriptors(s,p,f);
            begin(s,f,0);
            if (pipeline!=gpu.lastPipeline) {
                flush();
                if (SCENE) stream.pipeline(pipeline);
                else vkCmdBindPipeline(gpu.cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,pipeline);
                gpu.lastPipeline=pipeline;
            }
            dynamicState(s,scissor,surfaceHeight);
            int size=BATCH && starts==null && start==0 && instances==1 && mode==4 ? layout(p,count):0;
            if (pending!=0) {
                if (size!=0 && append(size,count)) return;
                flush();
            }
            int mapped=table?0:bind(mesh);
            if (size!=0) {
                pending=count;
                base=mapped;
                recordSize=size;
                bindings=Integer.bitCount(p.attributes);
                for (int i=0;i<bindings;i++) offsets[i]=input(i).offset;
            } else if (starts==null && SCENE) {
                int pos=SceneVisibility.ACTIVE ? commands.scene.packet(p,mesh,start,count,instances,uniformOffsets,ranges) : -1;
                if (pos>=0) stream.indirect(pos,!p.vertexIdentity);
                else stream.draw(count,instances,start,!p.vertexIdentity);
            }
            else if (starts==null) vkCmdDraw(gpu.cmd,count,instances,start,0);
            else {
                int step=share?20:16;
                int pos=indirect>=0 ? indirect : gpu.reserve(n*step,16);
                ByteBuffer arena=gpu.slot.arena.mapped;
                if (indirect<0) for (int i=0;i<n;i++) {
                    int base=pos+i*step,firstVertex=starts.get(starts.position()+i);
                    long command=packets==null?0:packets.command(firstVertex);
                    int vertices=command==0?counts.get(counts.position()+i):(int)(command>>>32);
                    if (command!=0) firstVertex=0;
                    arena.putInt(base,vertices).putInt(base+4,1);
                    if (share) arena.putInt(base+8,0).putInt(base+12,firstVertex).putInt(base+16,(int)command);
                    else arena.putInt(base+8,firstVertex).putInt(base+12,(int)command);
                }
                if (share) {
                    if (!indexedBound) {
                        if (SCENE) stream.index(indices.id);
                        else vkCmdBindIndexBuffer(gpu.cmd,indices.id,0,VK_INDEX_TYPE_UINT16);
                        indexedBound=true;
                    }
                    if (indirect>=0 && commands.counted) {
                        long id=gpu.slot.arena.id;
                        if (SCENE) stream.terrain(pos,n,true,true);
                        else vkCmdDrawIndexedIndirectCount(gpu.cmd,id,pos,id,pos+n*20L,n,step);
                        countDraws++;
                    } else if (SCENE) stream.terrain(pos,n,true,false);
                    else vkCmdDrawIndexedIndirect(gpu.cmd,gpu.slot.arena.id,pos,n,step);
                    indexed++;
                } else if (SCENE) stream.terrain(pos,n,false,false);
                else vkCmdDrawIndirect(gpu.cmd,gpu.slot.arena.id,pos,n,step);
            }
            if (Device.PROFILE) {
                categories.merge(p.name,1L,Long::sum);
                FrameStats.issued(p.name,n);
            }
            draws++;
            if (p.terrain && terrain++==0) {
                first=swap.presents;
                System.out.println("VULKAN_TERRAIN first="+first+" commands="+n);
            }
        }
    }
}
