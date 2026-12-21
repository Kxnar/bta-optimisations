package dev.kxnar.bta.vk;

import dev.kxnar.bta.mesh.TerrainPackets;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.HexFormat;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import static org.lwjgl.vulkan.VK13.*;
import static org.lwjgl.vulkan.KHRPushDescriptor.*;
import static dev.kxnar.bta.vk.Device.*;
import static dev.kxnar.bta.vk.Commands.*;

/** One ordered GPU command builder per submission. Only exact pinned vertex
 * programs have a clip proof. A different pack, missing source, extra stage,
 * unusual layout or oversized list keeps its full indirect draw. */
final class SceneVisibility {
    static final boolean ACTIVE=TerrainPackets.COMPUTE && ScenePackets.ENABLED
            && !Boolean.getBoolean("btaopt.disable.sceneVisibility");
    static final int LIMIT=1024, OUT=DrawCommands.PREFIX, RECORD=64;
    static final int SOURCE=OUT+LIMIT*16;
    static final int EXTRA=ACTIVE?LIMIT*(16+RECORD):0;
    private static final int MIN=Math.max(1,Integer.getInteger("btaopt.sceneMinimum",32));
    private static final int MODEL=1,SKIN=2,TEXT=3,FX=4;
    // Most sparse frames carry fewer commands than one compute workgroup.
    // After observing a small frame, write those records directly into the
    // ordinary indirect stream. Re-evaluate each submission, even on a cut.
    private int count,classified;
    private boolean sparse;
    private long dispatches,checked,culled,small;
    private final long[] types=new long[5];

    static int identify(String stage) {
        if (!ACTIVE) return 0;
        try {
            var bytes=stage.replace("\r","").strip().getBytes(StandardCharsets.UTF_8);
            return switch (HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))) {
                case "a682e4cbbd08b2c72deaffa71309df3d469d1bffe75e82f475f356eefd57224f",
                     "27f49c20689e4106f710e3ba8fb06d58b6cb0b1b488cb6ef493b53d1df195fe2",
                     "46516bbd7d026a00ac18fb527660220ceb49eb54af77916dfacdb450decb889d" -> MODEL;
                case "12e3636285af4cc283616d7f6413d476efa9c5505c56c4ce834b0ef587fe9bce" -> SKIN;
                case "383aae4199cb077413577a43baae9aeffe2f3cee3296a5fbb0b4e4bd938bb33a" -> TEXT;
                case "5f72beeb163e7f0324a0502ab3d740bc9c995283575ab70049ef1242c7e8af40" -> FX;
                default -> 0;
            };
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    // Validate static quad footprints and bound the entire immutable skinned
    // mesh, including vertices outside any one sub-draw. Discard on mutation.
    static final class Bound {
        float ax=Float.POSITIVE_INFINITY,ay=ax,az=ax,bx=-ax,by=bx,bz=bx;
        int bones;
        static Bound capture(Data data,int stride) {
            if (!ACTIVE || stride!=8 && stride!=27 || data.size%stride!=0) return null;
            Bound b=new Bound();
            ByteBuffer v=data.shadow;
            for (int i=0;i<data.size;i+=stride) {
                float x=v.getFloat(i),y=v.getFloat(i+4),z=0;
                if (stride==27) {
                    z=v.getFloat(i+8);
                    float bone=v.getFloat(i+23);
                    // The pinned tessellator adds 0.05. Mirror GLSL int(abone) truncation.
                    if (!(bone>=0 && bone<32)) return null;
                    b.bones|=1<<(int)bone;
                }
                if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) return null;
                b.ax=Math.min(x,b.ax); b.bx=Math.max(x,b.bx);
                b.ay=Math.min(y,b.ay); b.by=Math.max(y,b.by);
                b.az=Math.min(z,b.az); b.bz=Math.max(z,b.bz);
            }
            return b;
        }
    }

    int packet(Program p,Mesh mesh,int first,int n,int instances,int[] offsets,int[] ranges) {
        int kind=p.clipKind;
        if (kind==0 || count>=LIMIT || p.modules[2]!=0 || !p.blocks[0] || ranges[1]<256 || first<0
                || p.modelAt<0 || p.modelAt+64>p.bytes || gpu.storageLimit>0 && gpu.storageLimit<gpu.slot.arena.size) return -1;
        Attribute a=mesh.input[0];
        if (!a.enabled || a.divisor!=0 || a.type!=5126 || a.offset!=0 || a.stride<=0
                || first+(long)n>a.buffer.size/a.stride) return -1;
        if (++classified<MIN && sparse) {
            types[kind]++;
            small++;
            return -1;
        }
        Bound box=a.buffer.bound;
        int extra=0,bones=0,source=0,stride=0;
        if (kind==SKIN) {
            Attribute joint=mesh.input[3];
            if (box==null || box.bones==0 || a.width!=3 || a.stride!=27 || a.buffer.staticStride!=28
                    || !joint.enabled || joint.buffer!=a.buffer || joint.offset!=24 || joint.stride!=27
                    || joint.divisor!=0 || joint.type!=5126 || !p.blocks[2]
                    || ranges[3]<(32-Integer.numberOfLeadingZeros(box.bones))*64) return -1;
            bones=box.bones;
            extra=offsets[3];
        } else if (kind==MODEL) {
            if (a.width!=3 || a.stride<12 || n>64 || a.buffer.shadow==null || a.buffer.serial!=gpu.sent) return -1;
            stride=(a.stride+3)>>2;
            source=(a.buffer.arenaAt>>2)+stride*first;
        } else {
            Attribute pos=mesh.input[1],size=mesh.input[2];
            int low=kind==TEXT?0:-1;
            if (a.width!=2 || a.stride!=8 || box==null || box.ax<low || box.ay<low || box.bx>1 || box.by>1
                    || !pos.enabled || pos.divisor!=1 || pos.type!=5126 || pos.buffer.shadow==null
                    || pos.buffer.serial!=gpu.sent || !size.enabled || size.buffer!=pos.buffer || size.divisor!=1
                    || size.stride!=pos.stride || pos.offset<0 || (pos.offset&3)!=0 || instances>256) return -1;
            if (kind==TEXT) {
                if (pos.stride!=17 || pos.width!=2 || size.type!=5121 || size.normalized || size.width!=2
                        || size.offset!=pos.offset+8 || p.zAt<0 || p.zAt+4>p.bytes) return -1;
                extra=offsets[0]+p.zAt;
            } else if (pos.stride!=37 || pos.width!=3 || size.type!=5126 || size.offset!=pos.offset+12) return -1;
            stride=(pos.stride+3)>>2;
            if ((long)pos.offset+(long)instances*stride*4>(long)(pos.buffer.size/pos.stride)*stride*4) return -1;
            source=(pos.buffer.arenaAt+pos.offset)>>2;
        }
        int at=SOURCE+count*RECORD;
        var dst=gpu.slot.arena.mapped;
        dst.putInt(at,n).putInt(at+4,instances).putInt(at+8,first).putInt(at+12,kind|(stride<<8))
                .putInt(at+16,(offsets[0]+p.modelAt)>>2).putInt(at+20,offsets[1]>>2)
                .putInt(at+24,extra>>2).putInt(at+28,source);
        if (bones!=0) dst.putFloat(at+32,box.ax).putFloat(at+36,box.ay).putFloat(at+40,box.az)
                .putInt(at+44,bones).putFloat(at+48,box.bx).putFloat(at+52,box.by).putFloat(at+56,box.bz);
        types[kind]++;
        gpu.upload+=RECORD;
        return OUT+16*count++;
    }

    void emit(MemoryStack s,long pipeline,long layout) {
        sparse=classified<MIN;
        classified=0;
        if (count==0) return;
        int size=count;
        count=0;
        var arena=gpu.slot.arena.mapped;
        if (size<MIN) {
            for (int i=0;i<size;i++) {
                int at=SOURCE+i*RECORD,dst=OUT+i*16;
                arena.putLong(dst,arena.getLong(at)).putInt(dst+8,arena.getInt(at+8)).putInt(dst+12,0);
            }
            gpu.upload+=size*16L;
            small+=size;
            return;
        }
        var cmd=gpu.visibility(s);
        if (gpu.slot.hasDispatch) {
            var dep=VkMemoryBarrier.calloc(1,s);
            dep.get(0).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,0,dep,null,null);
        }
        var writes=VkWriteDescriptorSet.calloc(2,s);
        DrawCommands.buffer(s,writes.get(0),0,SOURCE,arena.capacity()-SOURCE);
        DrawCommands.buffer(s,writes.get(1),1,OUT,size*16);
        vkCmdPushDescriptorSetKHR(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,layout,0,writes);
        vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,pipeline);
        vkCmdPushConstants(cmd,layout,VK_SHADER_STAGE_COMPUTE_BIT,0,s.ints(size,SOURCE>>2));
        vkCmdDispatch(cmd,(size+63)/64,1,1);
        gpu.slot.hasDispatch=true;
        dispatches++;
        if (PROFILE) gpu.slot.retired.add(()->verify(arena,size));
    }

    private void verify(ByteBuffer arena,int size) {
        for (int i=0;i<size;i++) {
            int at=SOURCE+i*RECORD,dst=OUT+i*16,n=arena.getInt(dst);
            if (n!=0 && n!=arena.getInt(at) || arena.getInt(dst+4)!=arena.getInt(at+4)
                    || arena.getInt(dst+8)!=arena.getInt(at+8) || arena.getInt(dst+12)!=0)
                throw new AssertionError("invalid scene indirect command");
            checked++;
            if (n==0) culled++;
        }
    }
    String stats() {
        return "SCENE_VISIBILITY models="+types[MODEL]+" skin="+types[SKIN]+" text="+types[TEXT]
                +" particles="+types[FX]+" dispatches="+dispatches+" cpu="+small+" checked="+checked+" culled="+culled;
    }

    // Interval projection. Only discard a whole record when an enclosing box
    // is strictly outside one clip plane. Use the product of absolute factors
    // for the error margin, including cancellation in the view translation.
    static final String SHADER="""
        #version 450
        layout(local_size_x=64) in;
        layout(std430,binding=0) readonly buffer Scene { uint data[]; };
        layout(std430,binding=1) writeonly buffer OutputDraws { uvec4 draws[]; };
        layout(push_constant) uniform Range { uint n; uint base; };
        vec4 get4(uint p) {
            return uintBitsToFloat(uvec4(data[p],data[p+1],data[p+2],data[p+3]));
        }
        mat4 matrixAt(uint p) {
            return mat4(get4(p),get4(p+4),get4(p+8),get4(p+12));
        }
        mat4 magnitude(mat4 m) { return mat4(abs(m[0]),abs(m[1]),abs(m[2]),abs(m[3])); }
        bool outside(mat4 m,mat4 errorScale,vec3 lo,vec3 hi) {
            vec4 centre=vec4((lo+hi)*0.5,1);
            vec4 r=vec4((hi-lo)*0.5,0);
            vec4 pos=m*centre;
            vec4 margin=magnitude(m)*r + 0.0001*(errorScale*(abs(centre)+r)+vec4(1));
            if (any(isnan(pos)) || any(isinf(pos)) || any(isnan(margin)) || any(isinf(margin))) return false;
            return any(greaterThan(abs(pos.xyz)-margin.xyz,vec3(pos.w+margin.w)));
        }
        bool hidden(uint p) {
            uint kind=data[p+3]&255u, stride=data[p+3]>>8;
            uint matrices=data[p+5]-base, extra=data[p+6]-base, source=data[p+7]-base;
            mat4 projection=matrixAt(matrices), view=matrixAt(matrices+32);
            mat4 model=matrixAt(data[p+4]-base);
            mat4 clip=projection*view*model;
            mat4 scale=magnitude(projection)*magnitude(view)*magnitude(model);
            if (kind==2u) {
                vec3 lo=get4(p+8).xyz,hi=get4(p+12).xyz;
                for (uint mask=data[p+11];mask!=0;mask&=mask-1) {
                    mat4 bone=matrixAt(extra+uint(findLSB(mask))*16u);
                    if (!outside(clip*bone,scale*magnitude(bone),lo,hi)) return false;
                }
                return true;
            }
            uint samples=kind==1u?data[p]:data[p+1];
            vec3 lo=vec3(1e30),hi=-lo;
            for (uint i=0;i<samples;i++,source+=stride) {
                vec3 v=uintBitsToFloat(uvec3(data[source],data[source+1],data[source+2]));
                vec3 a=v,b=v;
                if (kind==3u) {
                    vec2 size=vec2(data[source+2]&255u,(data[source+2]>>8)&255u);
                    float z=uintBitsToFloat(data[extra]);
                    a=vec3(v.xy-vec2(3),z);
                    b=vec3(v.xy+size+vec2(4),z);
                } else if (kind==4u) {
                    float radius=abs(uintBitsToFloat(data[source+3]));
                    vec3 ext=radius*(abs(get4(matrices+48).xyz)+abs(get4(matrices+52).xyz));
                    a-=ext;
                    b+=ext;
                }
                if (any(isnan(a)) || any(isnan(b)) || any(isinf(a)) || any(isinf(b))) return false;
                lo=min(lo,a);
                hi=max(hi,b);
            }
            return outside(clip,scale,lo,hi);
        }
        void main() {
            uint i=gl_GlobalInvocationID.x;
            if (i>=n) return;
            uint p=i*16u;
            draws[i]=uvec4(hidden(p)?0u:data[p],data[p+1],data[p+2],0u);
        }
        """;
}
