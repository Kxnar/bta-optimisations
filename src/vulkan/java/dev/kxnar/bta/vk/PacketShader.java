package dev.kxnar.bta.vk;

/** BTA's terrain vertex shader with its inputs read from packets. See PacketEncoder for the layout. */
final class PacketShader {
    private PacketShader() {}

    /** @param src the shader after its inputs were replaced by one word attribute */
    static String from(String src) {
        src=src.replace("layout (location = 0) in vec3 aPos;","").replace("layout(location=1) in uvec4 attributes;","");
        String main="void main() {";
        int start=src.indexOf(main);
        String code=src.substring(start+main.length());
        for (String name:new String[]{"Pos","Normal","Color","LightShade","UV"}) code=code.replace("a"+name,"q"+name);
        String result=src.substring(0,start)+READ+code;
        if (Program.INPUT.matcher(result).find()) throw new IllegalStateException("terrain shader has other inputs");
        return result;
    }

    // Vertex fetch turns bytes into the nearest float of v/255 and v/127. One
    // division rounds differently on some of them, two exact products do not.
    private static final String READ="""
        layout(std430,binding=12) readonly buffer TerrainPackets { uvec4 words[]; };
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
                uvec4 quad=words[base+i];
                uint at=base+quad.y+2u*k;
                uvec4 a=words[at],b=words[at+1u];
                precise vec3 p=vec3(ivec3(uvec3(quad.x,quad.x>>10u,quad.x>>20u)&1023u)-16)+uintBitsToFloat(a.xyz);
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
