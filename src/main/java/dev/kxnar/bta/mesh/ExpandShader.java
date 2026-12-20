package dev.kxnar.bta.mesh;

/** Decode only already meshed unit faces into BTA's existing 28-byte triangle vertices. */
final class ExpandShader {
    private ExpandShader() {}
    static final String SOURCE="""
        #version 430 core
        layout(local_size_x=64) in;
        layout(std430, binding=0) readonly buffer Commands { uint src[]; };
        layout(std430, binding=1) writeonly buffer Vertices { uint dst[]; };

        void emitPoint(uint p, uvec3 xyz, uint normal, uint u, uint v, uint shade, uint light) {
            uvec3 position=floatBitsToUint(vec3(xyz));
            dst[p]=position.x;
            dst[p+1u]=position.y;
            dst[p+2u]=position.z;
            dst[p+3u]=0xffffffu | normal<<24u;
            dst[p+4u]=(normal>>8u) | u<<16u;
            dst[p+5u]=(u>>16u) | v<<16u;
            dst[p+6u]=(v>>16u) | shade<<16u | light<<24u;
        }

        void main() {
            uint i=gl_GlobalInvocationID.x;
            if (i>=src[3]) return;
            uint rec=src[4]+3u*i;
            uint data=src[rec], upper=src[rec+1u];
            uint p=src[5]+src[rec+2u]*42u;
            uint face=6u+60u*(((data>>12u)&255u)-1u)+10u*((data>>20u)&7u);
            uvec3 origin=uvec3(src[0]+(data&15u),src[1]+((data>>8u)&15u),src[2]+((data>>4u)&15u));
            uint corners=src[face+8u], normal=src[face+9u];
            bool run=(data>>31u)!=0u;
            uint length=run ? 1u+((upper>>8u)&15u) : 1u;
            for (uint x=0u;x<length;x++,p+=42u,origin.x++) {
                for (uint k=0u;k<4u;k++) {
                    uint bits=corners>>(3u*k);
                    uvec3 pos=origin+uvec3(bits&1u,(bits>>1u)&1u,(bits>>2u)&1u);
                    uint shade=(1u+((data>>(23u+k*2u))&3u))*255u/4u;
                    uint light=(upper>>(run ? 0u : k*8u))&255u;
                    uint u=src[face+2u*k], v=src[face+2u*k+1u];
                    emitPoint(p+(k==3u ? 35u : k*7u),pos,normal,u,v,shade,light);
                    if (k==0u || k==2u) emitPoint(p+(k==0u ? 21u : 28u),pos,normal,u,v,shade,light);
                }
            }
        }
        """;
}
