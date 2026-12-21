package dev.kxnar.bta.vk;

import dev.kxnar.bta.mesh.Backend;
import dev.kxnar.bta.mesh.TerrainPackets;
import java.nio.*;
import java.util.*;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import static org.lwjgl.vulkan.VK13.*;
import static org.lwjgl.vulkan.KHRPushDescriptor.*;
import static org.lwjgl.util.shaderc.Shaderc.*;
import static dev.kxnar.bta.vk.Device.*;
import static dev.kxnar.bta.vk.Commands.*;

/** One ordered indirect stream per visible list. The prefix of each independently
 * fenced arena retains commands. CPU writes only after the slot's fence, and
 * never over a range referenced earlier in the same command buffer. */
final class DrawCommands {
    static final int PREFIX=TerrainPackets.ENABLED ? 512<<10 : 0;
    static final class Cache {
        final IdentityHashMap<IntBuffer,Batch> lists=new IdentityHashMap<>();
        int used;
        boolean full;
        void begin() {
            if (full) {
                lists.clear();
                used=0;
                full=false;
            }
        }
        Batch allocate(IntBuffer key,int n) {
            int begin=(used+gpu.storageAlignment-1)&-gpu.storageAlignment;
            if (begin+n*20+4>PREFIX || lists.size()>=512) {
                full=true;
                return null;
            }
            used=begin+n*20+4;
            Batch b=new Batch(begin,n);
            lists.put(key,b);
            return b;
        }
    }
    private static final class Batch {
        final int position;
        final IntBuffer first,sizes;
        final int[] view=TerrainPackets.COMPUTE ? new int[20] : null;
        boolean computed,table;
        long version,seen=-1;
        Batch(int offset,int n) {
            position=offset;
            first=IntBuffer.allocate(n);
            sizes=IntBuffer.allocate(n);
        }
    }

    private static final int MIN_COMPUTE=Integer.getInteger("btaopt.computeMinimum",16);
    private static final boolean GROUP=!Boolean.getBoolean("btaopt.disable.groupCompute");
    boolean table,counted;
    private long small,passBreaks,zeroReject;
    final SceneVisibility scene=new SceneVisibility();
    private long layout,reduce,generate,compact,depthSampler,objects;
    void buildScene(MemoryStack s) { scene.emit(s,objects,layout); }
    private long reused,uploads,dispatches,pyramids,checked,rejected,orthographic;
    private final int[] view=new int[20];
    private final float[] values=new float[16];
    private final Matrix4f projection=new Matrix4f(),mv=new Matrix4f(),clip=new Matrix4f(),model=new Matrix4f();

    String stats() {
        return " reused="+reused+" cmd_bytes="+uploads+" dispatches="+dispatches+
                " pyramids="+pyramids+" checked="+checked+" rejected="+rejected+" ortho="+orthographic
                +" small="+small+" breaks="+passBreaks+" zero_reject="+zeroReject;
    }

    private long compile(MemoryStack s,String source) {
        long shader=ShaderCache.module(s,source,shaderc_compute_shader,"terrain-comp");
        var out=s.mallocLong(1);
        try {
            var ci=VkComputePipelineCreateInfo.calloc(1,s);
            ci.get(0).sType$Default().layout(layout).stage().sType$Default()
                    .stage(VK_SHADER_STAGE_COMPUTE_BIT).module(shader).pName(s.UTF8("main"));
            check(vkCreateComputePipelines(gpu.dev,0,ci,null,out));
            long pipeline=out.get(0);
            gpu.cleanup.push(()->vkDestroyPipeline(gpu.dev,pipeline,null));
            return pipeline;
        } finally { vkDestroyShaderModule(gpu.dev,shader,null); }
    }

    void init() {
        if (!TerrainPackets.COMPUTE) return;
        try (var s=MemoryStack.stackPush()) {
            var bindings=VkDescriptorSetLayoutBinding.calloc(4,s);
            for (int i=0;i<4;i++) bindings.get(i).binding(i).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT)
                    .descriptorType(i==3?VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER:VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
            var out=s.mallocLong(1);
            check(vkCreateDescriptorSetLayout(gpu.dev,VkDescriptorSetLayoutCreateInfo.calloc(s).sType$Default()
                    .flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR).pBindings(bindings),null,out));
            long set=out.get(0);
            gpu.cleanup.push(()->vkDestroyDescriptorSetLayout(gpu.dev,set,null));
            var pc=VkPushConstantRange.calloc(1,s);
            pc.get(0).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).size(96);
            check(vkCreatePipelineLayout(gpu.dev,VkPipelineLayoutCreateInfo.calloc(s).sType$Default()
                    .pSetLayouts(s.longs(set)).pPushConstantRanges(pc),null,out));
            layout=out.get(0);
            gpu.cleanup.push(()->vkDestroyPipelineLayout(gpu.dev,layout,null));
            generate=compile(s,ComputeShader.generate(Backend.HIZ));
            if (SceneVisibility.ACTIVE) objects=compile(s,SceneVisibility.SHADER);
            if (gpu.countDraws) compact=compile(s,ComputeShader.compact(Backend.HIZ));
            if (Backend.HIZ) {
                reduce=compile(s,ComputeShader.REDUCE);
                check(vkCreateSampler(gpu.dev,VkSamplerCreateInfo.calloc(s).sType$Default(),null,out));
                depthSampler=out.get(0);
                gpu.cleanup.push(()->vkDestroySampler(gpu.dev,depthSampler,null));
            }
        }
    }

    private void matrix(Matrix4f m,ByteBuffer b,int offset) {
        for (int i=0;i<16;i++) values[i]=b.getFloat(offset+i*4);
        m.set(values);
    }

    private void transform(Program program) {
        int binding=program.bindings[0];
        ByteBuffer matrices=blocks[binding].shadow;
        matrix(projection,matrices,blockAt[binding]);
        matrix(mv,matrices,blockAt[binding]+128);
        matrix(model,program.data,program.locations.get("model"));
        clip.set(projection).mul(mv).mul(model).get(values);
        for (int i=0;i<16;i++) view[i]=Float.floatToRawIntBits(values[i]);
        int flags=clip.isFinite()?1:0;
        view[16]=view[17]=view[18]=0;
        mv.mul(model);
        if (flags!=0 && cull && front==2305 && face==1029 && !blend && projection.m33()==0 && projection.m23()==-1
                && projection.m00()>0 && projection.m11()>0 && projection.m32()<0
                && projection.m01()==0 && projection.m02()==0 && projection.m10()==0 && projection.m12()==0
                && mv.m03()==0 && mv.m13()==0 && mv.m23()==0 && mv.m33()==1 && mv.determinant()>0) {
            mv.invertAffine();
            if (mv.isFinite()) {
                flags|=2;
                view[16]=Float.floatToRawIntBits(mv.m30());
                view[17]=Float.floatToRawIntBits(mv.m31());
                view[18]=Float.floatToRawIntBits(mv.m32());
            }
        }
        view[19]=flags;
    }

    private static boolean depthEligible(Target f,int n) {
        return Backend.HIZ && n>=16 && viewFull(f) && test && writeDepth && !blend && !offset
                && (compare==513 || compare==515) && f.z.layout==VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
    }

    private static boolean viewFull(Target f) {
        return f.z!=null && f.z.levels==1 && f.rgba!=null && !f.rgba.surface
                && viewport[0]==0 && viewport[1]==0 && f.z.w==viewport[2] && f.z.h==viewport[3]
                && f.z.w<=4096 && f.z.h<=4096;
    }

    static int budget(Target f,int n) {
        int need=20*n+4+gpu.storageAlignment;
        if (TerrainPackets.COMPUTE) {
            need+=16*n+2*gpu.storageAlignment;
            if (Backend.HIZ && viewFull(f)) need+=pyramidBytes(f.z);
        }
        return need;
    }
    private static int pyramidBytes(Texture depth) { return ((depth.w+31)/32)*((depth.h+31)/32)*260; }

    int prepare(MemoryStack s,Program program,Target f,IntBuffer starts,IntBuffer counts,TerrainPackets packets) {
        int n=starts.remaining();
        // Photo Mode's orthographic pass must stay intact across the entity
        // and terrain draws. A compute dispatch here would end that pass.
        boolean compute=TerrainPackets.COMPUTE && (n>=MIN_COMPUTE || Backend.HIZ);
        if (!compute && TerrainPackets.COMPUTE) small++;
        if (compute) {
            transform(program);
            if (projection.m33()!=0 || projection.m23()!=-1) {
                compute=false;
                orthographic++;
            }
        }
        boolean depth=compute && depthEligible(f,n);
        counted=compute && gpu.countDraws && n<=1024;
        Cache cache=gpu.slot.cache;
        Batch b=depth?null:cache.lists.get(starts);
        if (b!=null && b.version==packets.version() && b.first.equals(starts) && b.sizes.equals(counts)
                && b.computed==compute && (!compute || Arrays.equals(b.view,view))) {
            b.seen=gpu.sent;
            table=b.table;
            reused++;
            return b.position;
        }
        if (!depth && (b==null || b.first.capacity()<n || b.seen==gpu.sent)) b=cache.allocate(starts,n);
        int pos=b==null ? gpu.reserve(n*20+(counted?4:0),gpu.storageAlignment) : b.position;
        if (b!=null) {
            b.first.clear().put(0,starts,starts.position(),n).limit(n);
            b.sizes.clear().put(0,counts,counts.position(),n).limit(n);
            b.version=packets.version();
            b.seen=gpu.sent;
            b.computed=compute;
            if (compute) System.arraycopy(view,0,b.view,0,view.length);
        }
        table=true;
        if (compute) {
            // GPU-generated bytes are not host uploads.
            if (b==null) gpu.upload-=n*20L+(counted?4:0);
            generate(s,starts,counts,packets,pos,depth?f.z:null);
        } else {
            if (b!=null) gpu.upload+=20L*n;
            uploads+=n*20L;
            ByteBuffer dst=gpu.slot.arena.mapped;
            for (int i=0;i<n;i++) {
                int first=starts.get(starts.position()+i),at=pos+20*i;
                long cmd=packets.command(first);
                table&=(cmd&0x40000000L)!=0;
                dst.putInt(at,cmd==0?counts.get(counts.position()+i):(int)(cmd>>>32))
                        .putInt(at+4,1).putInt(at+8,0).putInt(at+12,cmd==0?first:0).putInt(at+16,(int)cmd);
            }
        }
        if (b!=null) b.table=table;
        return pos;
    }

    static void buffer(MemoryStack s,VkWriteDescriptorSet write,int binding,int offset,int length) {
        var span=VkDescriptorBufferInfo.malloc(1,s);
        span.get(0).set(gpu.slot.arena.id,offset,length);
        write.sType$Default().dstBinding(binding).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .descriptorCount(1).pBufferInfo(span);
    }

    private void generate(MemoryStack s,IntBuffer starts,IntBuffer counts,TerrainPackets packets,int dest,Texture depth) {
        int n=starts.remaining(),src=gpu.reserve(n*16,gpu.storageAlignment);
        ByteBuffer arena=gpu.slot.arena.mapped;
        uploads+=16L*n;
        for (int i=0;i<n;i++) {
            int first=starts.get(starts.position()+i),at=src+i*16;
            long cmd=packets.command(first),bounds=packets.bounds(first);
            table&=(cmd&0x40000000L)!=0;
            arena.putInt(at,cmd==0?first:(int)bounds)
                    .putInt(at+4,cmd==0?counts.get(counts.position()+i):(int)(cmd>>>32))
                    .putInt(at+8,(int)cmd).putInt(at+12,(int)(bounds>>>32));
        }
        boolean group=GROUP && depth==null;
        if (!group) {
            if (gpu.rendering) passBreaks++;
            gpu.endPass();
        }
        // Visibility and primary buffers use the same externally synchronized pool.
        if (ScenePackets.ENABLED) pipe.stream.drain();
        var cmd=group?gpu.visibility(s):gpu.cmd;
        if (group) gpu.slot.hasDispatch=true;
        var writes=VkWriteDescriptorSet.calloc(Backend.HIZ?4:2,s);
        buffer(s,writes.get(0),0,src,n*16);
        buffer(s,writes.get(1),1,dest,n*20+(counted?4:0));
        if (Backend.HIZ) {
            int bytes=depth==null?4:pyramidBytes(depth);
            int at=gpu.reserve(bytes,gpu.storageAlignment);
            gpu.upload-=bytes;
            buffer(s,writes.get(2),2,at,bytes);
            if (depth!=null) {
                depth.layout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                var sample=VkDescriptorImageInfo.malloc(1,s);
                sample.get(0).set(depthSampler,depth.view,depth.layout);
                writes.get(3).sType$Default().dstBinding(3).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .descriptorCount(1).pImageInfo(sample);
            } else writes.limit(3);
        }
        vkCmdPushDescriptorSetKHR(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,layout,0,writes);
        var barrier=VkMemoryBarrier.calloc(1,s);
        barrier.get(0).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT);
        if (depth!=null) {
            vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,reduce);
            vkCmdDispatch(cmd,(depth.w+31)/32,(depth.h+31)/32,1);
            barrier.get(0).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,0,barrier,null,null);
            pyramids++;
        }
        var params=s.malloc(96);
        for (int value:view) params.putInt(value);
        params.putInt(n).putInt(depth==null?0:depth.w).putInt(depth==null?0:depth.h).putInt(0).flip();
        vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,counted?compact:generate);
        vkCmdPushConstants(cmd,layout,VK_SHADER_STAGE_COMPUTE_BIT,0,params);
        vkCmdDispatch(cmd,counted?1:(n+63)/64,1,1);
        if (!group) {
            barrier.get(0).dstAccessMask(VK_ACCESS_INDIRECT_COMMAND_READ_BIT);
            vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT,0,barrier,null,null);
        }
        dispatches++;
        if (Backend.AUDIT || PROFILE) {
            boolean ordered=counted;
            gpu.slot.retired.add(()->checkCommands(arena,src,dest,n,ordered));
        }
    }

    private void checkCommands(ByteBuffer arena,int from,int to,int n,boolean compacted) {
        long before=rejected;
        if (compacted) {
            int size=arena.getInt(to+n*20);
            if (size<0 || size>n) throw new AssertionError("GPU draw count");
            int out=0;
            for (int i=0;i<n;i++,from+=16) {
                int address=arena.getInt(from+8);
                int first=address==0?arena.getInt(from):0;
                if (out<size && arena.getInt(to+16)==address && arena.getInt(to+12)==first
                        && arena.getInt(to)==arena.getInt(from+4)) {
                    if (arena.getInt(to+4)!=1 || arena.getInt(to+8)!=0) throw new AssertionError("GPU index range");
                    out++;
                    to+=20;
                } else if ((arena.getInt(from+12)&0x400000)==0)
                    throw new AssertionError("GPU discarded unbounded command");
            }
            if (size!=out) throw new AssertionError("GPU command order");
            checked+=n;
            rejected+=n-out;
            if (out==n) zeroReject++;
            return;
        }
        for (int i=0;i<n;i++,from+=16,to+=20) {
            int address=arena.getInt(from+8),first=address==0?arena.getInt(from):0;
            int count=arena.getInt(to);
            if ((count!=arena.getInt(from+4) && (count!=0 || arena.getInt(from+12)==0))
                    || arena.getInt(to+4)!=1 || arena.getInt(to+8)!=0 || arena.getInt(to+12)!=first
                    || arena.getInt(to+16)!=address) throw new AssertionError("corrupt GPU terrain command");
            if (count==0 && arena.getInt(from+4)>0) rejected++;
            checked++;
        }
        if (before==rejected) zeroReject++;
    }
}
