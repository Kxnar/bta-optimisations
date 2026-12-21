package dev.kxnar.bta.vk;

import dev.kxnar.bta.mesh.DepthShader;

/** Zero the index count in place, so opaque and translucent order never changes.
 * The optional pyramid contains only depth already written in this frame. */
final class ComputeShader {
    private ComputeShader() {}
    static final String REDUCE=DepthShader.REDUCE.replace("binding=15","binding=3").replace("binding=4","binding=2");

    static String generate(boolean depth) {
        return INPUT+(depth?DEPTH:"")+COMMAND.replace("// DEPTH",depth?
                "if (width>0 && hidden(lo,hi)) return true;":"");
    }

    // One workgroup per list. Two 32-bit ballots produce stable ranks within
    // a stripe. All lanes advance by the same live count before the next stripe.
    // An atomic append per survivor would change translucent primitive order.
    static String compact(boolean depth) {
        String source=generate(depth);
        return source.substring(0,source.lastIndexOf("void main()"))+COMPACT;
    }

    private static final String COMPACT="""
        shared uint ballot[2];
        void main() {
            uint lane=gl_LocalInvocationIndex, word=lane>>5, bit=1u<<(lane&31u);
            uint emitted=0;
            for (uint start=0;start<count;start+=64u) {
                if (lane<2u) ballot[lane]=0u;
                barrier();
                uint i=start+lane;
                uvec4 r=uvec4(0);
                bool live=false;
                if (i<count) {
                    r=ranges[i];
                    live=!culled(r);
                    if (live) atomicOr(ballot[word],bit);
                }
                barrier();
                uint low=ballot[0], high=ballot[1];
                if (live) {
                    uint rank=uint(bitCount((word==0u?low:high)&(bit-1u)));
                    if (word!=0u) rank+=uint(bitCount(low));
                    uint p=(emitted+rank)*5u;
                    draw[p]=r.y;
                    draw[p+1u]=1u;
                    draw[p+2u]=0u;
                    draw[p+3u]=r.z==0u?r.x:0u;
                    draw[p+4u]=r.z;
                }
                emitted+=uint(bitCount(low)+bitCount(high));
                barrier();
            }
            if (lane==0u) draw[count*5u]=emitted;
        }
        """;

    private static final String INPUT="""
        #version 450
        layout(local_size_x=64) in;
        layout(std430,binding=0) readonly buffer Candidates { uvec4 ranges[]; };
        layout(std430,binding=1) writeonly buffer Commands { uint draw[]; };
        layout(push_constant) uniform Params {
            mat4 clip;
            vec3 eye;
            uint flags;
            uint count;
            int width, height, pad;
        };
        """;

    private static final String DEPTH="""
        layout(std430,binding=2) readonly buffer Pyramid { float values[]; };
        bool hidden(vec3 lo, vec3 hi) {
            if (any(lessThan(lo.xy,vec2(-1))) || any(greaterThan(hi.xy,vec2(1)))) return false;
            ivec2 viewport=ivec2(width,height);
            ivec2 a=max(ivec2(0),ivec2((lo.xy*0.5+0.5)*viewport)-2);
            ivec2 e=min(viewport-1,ivec2((hi.xy*0.5+0.5)*viewport)+2);
            float z=lo.z*0.5+0.5-0.00002;
            for (int y=a.y/32;y<=e.y/32;y++) for (int x=a.x/32;x<=e.x/32;x++) {
                int base=(x+y*((width+31)/32))*65;
                if (values[base]<z) continue;
                ivec2 start=max(ivec2(0),a/4-ivec2(x,y)*8),end=min(ivec2(7),e/4-ivec2(x,y)*8);
                for (int j=start.y;j<=end.y;j++) for (int i=start.x;i<=end.x;i++)
                    if (!(values[base+1+j*8+i]<z)) return false;
            }
            return true;
        }
        """;

    private static final String COMMAND="""
        bool culled(uvec4 r) {
            if ((r.w&0x400000u)==0u || flags==0u) return false;
            vec3 a=vec3(r.x&1023u,(r.x>>10)&511u,(r.x>>19)&1023u);
            vec3 b=a+vec3(uvec3(r.w,r.w>>5,r.w>>10)&31u);
            uint mask=(r.w>>15)&127u;
            if ((flags&2u)!=0u && (mask&64u)==0u) {
                bool front=((mask&1u)!=0u && eye.x<=b.x+0.5) || ((mask&2u)!=0u && eye.x>=a.x-0.5)
                        || ((mask&4u)!=0u && eye.y<=b.y+0.5) || ((mask&8u)!=0u && eye.y>=a.y-0.5)
                        || ((mask&16u)!=0u && eye.z<=b.z+0.5) || ((mask&32u)!=0u && eye.z>=a.z-0.5);
                if (!front) return true;
            }
            vec3 lo=vec3(1e30),hi=vec3(-1e30);
            for (uint i=0u;i<8u;i++) {
                vec3 v=mix(a-0.125,b+0.125,vec3(uvec3(i,i>>1,i>>2)&1u));
                vec4 h=clip*vec4(v,1.0);
                if (!(h.w>0.01) || h.z<=-h.w) return false;
                vec3 p=h.xyz/h.w;
                lo=min(lo,p);hi=max(hi,p);
            }
            if (any(greaterThan(lo,vec3(1.001))) || any(lessThan(hi,vec3(-1.001)))) return true;
            // DEPTH
            return false;
        }
        void main() {
            uint i=gl_GlobalInvocationID.x;
            if (i>=count) return;
            uvec4 r=ranges[i];
            uint p=i*5u;
            draw[p]=culled(r)?0u:r.y;
            draw[p+1u]=1u;
            draw[p+2u]=0u;
            draw[p+3u]=r.z==0u?r.x:0u;
            draw[p+4u]=r.z;
        }
        """;
}
