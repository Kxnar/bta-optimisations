package dev.kxnar.bta.vulkan;

/** BTA's terrain vertex shader with its inputs read from packets. See MeshPacketEncoder for the layout. */
final class MeshPacketShader {
    private MeshPacketShader() {}

    /** @param src the shader after its inputs were replaced by one word attribute */
    static String from(String src) {
        src = src.replace("layout (location = 0) in vec3 aPos;", "")
                .replace("layout(location=1) in uvec4 attributes;", "");
        String main = "void main() {";
        int start = src.indexOf(main);
        String code = src.substring(start + main.length());
        for (String name : new String[] {"Pos", "Normal", "Color", "LightShade", "UV"})
            code = code.replace("a" + name, "q" + name);
        String result = src.substring(0, start) + READ + code;
        if (ShaderProgram.INPUT.matcher(result).find())
            throw new IllegalStateException("terrain shader has other inputs");
        return result;
    }

    // Vertex fetch turns bytes into the nearest float of v/255 and v/127. One
    // division rounds differently on some of them, two exact products do not.
    private static final String READ = """
        layout(std430,binding=12) readonly buffer TerrainPackets { uvec4 words[]; };
        const uint FACES=0x4000000u;
        vec3 normU8(uint v) {
            vec3 f=vec3(v&255u,(v>>8u)&255u,(v>>16u)&255u);
            precise vec3 hi=f*uintBitsToFloat(0x3b808000u);
            precise vec3 lo=f*uintBitsToFloat(0x33808081u);
            precise vec3 r=hi+lo;
            return r;
        }
        vec3 normS8(uint v) {
            vec3 f=vec3(bitfieldExtract(ivec3(int(v),int(v>>8u),int(v>>16u)),0,8));
            precise vec3 hi=f*uintBitsToFloat(0x3c010200u);
            precise vec3 lo=f*uintBitsToFloat(0x31810204u);
            precise vec3 r=hi+lo;
            return max(vec3(-1.0),r);
        }
        void main() {
            vec3 qPos,qColor,qNormal;
            vec2 qLightShade,qUV;
            uint base=uint(gl_InstanceIndex)&0x03ffffffu,i=uint(gl_VertexIndex)>>2u,k=uint(gl_VertexIndex)&3u;
            if (gl_InstanceIndex<0) {
                uvec4 quad;
                ivec3 more=ivec3(0);
                if (i>=FACES) {
                    // Merged quads: this is the number of a face, and the address is that of the index.
                    uvec4 index=words[base];
                    uint face=i-FACES,low=0u,high=index.y,before=0u;
                    while (high-low>1u) {
                        uint middle=(low+high)>>1u;
                        uint first=(words[base+1u+(middle>>3u)][(middle>>1u)&3u]>>(16u*(middle&1u)))&0xffffu;
                        if (first<=face) { low=middle; before=first; }
                        else high=middle;
                    }
                    base-=index.x;
                    quad=words[base+low];
                    uint axis=(quad.y>>28u)&3u,wide=((quad.y>>20u)&15u)+1u;
                    int u=int((face-before)%wide),v=int((face-before)/wide);
                    if (axis==1u) more=ivec3(0,u,v);
                    else if (axis==2u) more=ivec3(u,0,v);
                    else if (axis==3u) more=ivec3(u,v,0);
                } else quad=words[base+i];
                uint at=base+(quad.y&0x000fffffu)+2u*k;
                uvec4 a=words[at],b=words[at+1u];
                precise vec3 p=vec3(ivec3(uvec3(quad.x,quad.x>>10u,quad.x>>20u)&1023u)-16+more)+uintBitsToFloat(a.xyz);
                qPos=p;
                qColor=normU8(a.w);
                qNormal=normS8((a.w>>24u)|(b.x<<8u));
                qUV=uintBitsToFloat(b.yz);
                qLightShade=vec2((quad.z>>(8u*k))&255u,(quad.w>>(8u*k))&255u);
            } else {
                uvec4 head=words[base];
                uvec4 pair=words[base+head.w+(i>>1u)];
                uvec2 quad=(i&1u)==0u?pair.xy:pair.zw;
                uvec4 corner=words[base+1u+24u*(((quad.x>>12u)&255u)-1u)+4u*((quad.x>>20u)&7u)+k];
                uint bits=corner.z>>(3u*k);
                qPos=vec3(ivec3(head.xyz)+ivec3(uvec3(quad.x,quad.x>>8u,quad.x>>4u)&15u)+ivec3(uvec3(bits,bits>>1u,bits>>2u)&1u));
                qColor=vec3(1.0);
                qNormal=normS8(corner.w);
                qUV=uintBitsToFloat(corner.xy);
                qLightShade=vec2((1u+((quad.x>>(23u+2u*k))&3u))*255u/4u,(quad.y>>(8u*k))&255u);
            }
        """;
}
