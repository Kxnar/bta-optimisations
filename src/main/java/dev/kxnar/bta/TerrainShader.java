package dev.kxnar.bta;

/** One invocation per cell. The density map already includes BTA's two river passes. */
final class TerrainShader {
    static final String SOURCE="""
        #version 430 core
        #extension GL_ARB_gpu_shader_int64 : require
        layout(local_size_x=64) in;
        layout(std430,binding=0) readonly buffer InputData {
            uvec4 header;
            uvec4 ids;
            double density[];
        };
        layout(std430,binding=1) writeonly buffer OutputData { uint result[]; };

        // Jump the 48-bit affine recurrence in Java's blob, Y, X, Z order.
        // Any bounded-int rejection invalidates this entire independent dispatch.
        uint floorBits(uint ordinal) {
            uint64_t state=uint64_t(header.x) | (uint64_t(header.y)<<32);
            uint64_t multiplier=0x5deece66dul, addend=11ul;
            for (uint n=ordinal+1u; n!=0u; n>>=1u) {
                if ((n & 1u)!=0u) state=state*multiplier+addend;
                addend*=multiplier+1ul;
                multiplier*=multiplier;
            }
            return uint(state>>17)&0x7fffffffu;
        }

        void main() {
            uint cell=gl_GlobalInvocationID.x;
            uint x=cell&15u,z=(cell>>4)&15u,y=cell>>8;
            uint height=header.z;
            uint stride=height/8u+1u;
            uint p=((x/4u)*5u+z/4u)*stride+y/8u;
            precise dvec4 low=dvec4(density[p],density[p+stride],density[p+5u*stride],density[p+6u*stride]);
            ++p;
            precise dvec4 high=dvec4(density[p],density[p+stride],density[p+5u*stride],density[p+6u*stride]);
            precise dvec4 stepY=(high-low)*0.125lf;
            for (uint i=0u;i<(y&7u);i++) low+=stepY;
            precise dvec2 pair=low.xy;
            precise dvec2 stepX=(low.zw-pair)*0.25lf;
            for (uint i=0u;i<(x&3u);i++) pair+=stepX;
            precise double value=pair.x;
            precise double stepZ=(pair.y-value)*0.25lf;
            for (uint i=0u;i<(z&3u);i++) value+=stepZ;
            uint ordinal=(((x/4u)*4u+z/4u)*height+y)*16u+(x&3u)*4u+(z&3u);
            uint bits=floorBits(ordinal);
            uint roll=bits%5u;
            uint id=y<=roll ? ids.x : value>0.0lf ? ids.y : y<header.w ? ids.z : 0u;
            result[cell]=bits>=2147483645u ? 0xffffffffu : id | (roll<<16);
            #ifdef CHECK_VALUES
            uvec2 raw=unpackDouble2x32(value);
            result[height*256u+cell*2u]=raw.x;
            result[height*256u+cell*2u+1u]=raw.y;
            #endif
        }
        """;
}
