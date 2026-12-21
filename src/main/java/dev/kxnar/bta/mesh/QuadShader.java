package dev.kxnar.bta.mesh;

/** Backend independent GLSL shared by the packed terrain pipelines.
 * The caller assigns the storage binding, draw index and matrix interface. */
public final class QuadShader {
    private QuadShader() {}
    // X Z Y nibbles match the CPU halo walk. Bit 29 marks indexed quad draws (4 verts/quad),
    // bit 30 selects CornerTable, bit 31 selects free-form. Zero selects stock VAO fallback.
    public static final String VERTEX="""
        layout(std430,binding=7) readonly buffer TerrainQuads { uvec4 words4[]; };
        uniform vec4 uEyeCull;
        // FACE
        // VARYINGS
        vec3 normU8(uint v) {
            vec3 f=vec3(v&255u,(v>>8u)&255u,(v>>16u)&255u);
            precise vec3 hi=f*uintBitsToFloat(0x3b808000u);
            precise vec3 lo=f*uintBitsToFloat(0x33808081u);
            precise vec3 r=hi+lo;
            return r;
        }
        vec3 normS8(uint v) {
            ivec3 s=bitfieldExtract(ivec3(int(v),int(v>>8u),int(v>>16u)),0,8);
            vec3 f=vec3(s);
            precise vec3 hi=f*uintBitsToFloat(0x3c010200u);
            precise vec3 lo=f*uintBitsToFloat(0x31810204u);
            precise vec3 r=hi+lo;
            return max(vec3(-1.0),r);
        }
        uvec3 xyz(uint b) { return uvec3(b,b>>8u,b>>4u)&15u; }
        uvec3 corner(uint b) { return uvec3(b,b>>1u,b>>2u)&1u; }
        void main() {
            vec3 qPos=aPos, qColor=aColor, qNormal=aNormal;
            vec2 qLightShade=aLightShade, qUV=aUV;
            // DEFAULT
            uint address=uint(gl_BaseInstanceARB);
            if (address!=0u) {
                uint base4=(address&0x00ffffffu)-1u;
                uint i,k;
                if ((address&0x20000000u)!=0u) {
                    i=uint(gl_VertexID)>>2u;
                    k=uint(gl_VertexID)&3u;
                } else {
                    uint v=uint(gl_VertexID)%6u;
                    i=uint(gl_VertexID)/6u;
                    k=v<3u?v:(v==3u?0u:v-2u);
                }
                if ((address&0x40000000u)!=0u) {
                    uvec4 desc=words4[base4+i];
                    if ((desc.x&0x80000000u)==0u) {
                        uvec4 attr=words4[base4+desc.y+k];
                        qPos=vec3((uvec3(desc.x,desc.x>>10u,desc.x>>20u)&1023u)+corner(attr.y>>16u));
                        if (uEyeCull.w!=0.0) {
                            uint dir=(attr.y>>19u)&7u;
                            if (dir<6u) {
                                float diff=dir<2u ? (uEyeCull.x-qPos.x) : dir<4u ? (uEyeCull.y-qPos.y) : (uEyeCull.z-qPos.z);
                                if ((dir&1u)==0u ? diff>0.5 : diff<-0.5) { gl_Position=vec4(0.0,0.0,2.0,1.0); return; }
                            }
                        }
                        qColor=normU8(attr.x);
                        qNormal=normS8((attr.x>>24u)|(attr.y<<8u));
                        qUV=uintBitsToFloat(attr.zw);
                        qLightShade=vec2((desc.z>>(k*8u))&255u,(desc.w>>(k*8u))&255u);
                    } else {
                        uint p4=base4+desc.y;
                        uvec3 pb=k==0u ? words4[p4].xyz
                                : k==1u ? uvec3(words4[p4].w,words4[p4+1u].xy)
                                : k==2u ? uvec3(words4[p4+1u].zw,words4[p4+2u].x)
                                : words4[p4+2u].yzw;
                        uvec4 attr=words4[p4+3u+k];
                        qPos=uintBitsToFloat(pb);
                        qColor=normU8(attr.x);
                        qNormal=normS8((attr.x>>24u)|(attr.y<<8u));
                        qUV=uintBitsToFloat(attr.zw);
                        qLightShade=vec2((attr.y>>16u)&255u,attr.y>>24u);
                    }
                } else if ((address&0x80000000u)==0u) {
                    uvec4 hdr=words4[base4];
                    uint path=hdr.w>>16u;
                    uvec2 rec;
                    if (path==0u) {
                        uvec4 pair=words4[base4+hdr.w+(i>>1u)];
                        rec=(i&1u)==0u ? pair.xy : pair.zw;
                    } else {
                        uint tile=words4[base4+path+(i>>2u)][i&3u];
                        rec=words4[base4+(hdr.w&65535u)+(tile&65535u)].xy;
                        rec.x+=tile>>16u;
                    }
                    uint key=rec.x;
                    uvec3 origin=hdr.xyz+xyz(key);
                    uint tBase=base4+1u+24u*(((key>>12u)&255u)-1u)+4u*((key>>20u)&7u);
                    uvec4 tmpl=words4[tBase+k];
                    uint bits=tmpl.z;
                    // REJECT
                    qPos=vec3(origin+corner(bits>>(3u*k)));
                    if (uEyeCull.w!=0.0) {
                        uint dir=tmpl.w>>24u;
                        if (dir<6u) {
                            float diff=dir<2u ? (uEyeCull.x-qPos.x) : dir<4u ? (uEyeCull.y-qPos.y) : (uEyeCull.z-qPos.z);
                            if ((dir&1u)==0u ? diff>0.5 : diff<-0.5) { gl_Position=vec4(0.0,0.0,2.0,1.0); return; }
                        }
                    }
                    qNormal=normS8(tmpl.w);
                    qColor=vec3(1.0);
                    qLightShade=vec2((1u+((key>>(23u+2u*k))&3u))*255u/4u,(rec.y>>(8u*k))&255u);
                    qUV=uintBitsToFloat(tmpl.xy);
                } else {
                    uint p4=base4+7u*i;
                    uvec3 pb=k==0u ? words4[p4].xyz
                            : k==1u ? uvec3(words4[p4].w,words4[p4+1u].xy)
                            : k==2u ? uvec3(words4[p4+1u].zw,words4[p4+2u].x)
                            : words4[p4+2u].yzw;
                    uvec4 attr=words4[p4+3u+k];
                    qPos=uintBitsToFloat(pb);
                    qColor=normU8(attr.x);
                    qNormal=normS8((attr.x>>24u)|(attr.y<<8u));
                    qUV=uintBitsToFloat(attr.zw);
                    qLightShade=vec2((attr.y>>16u)&255u,attr.y>>24u);
                }
            }
            // FALLBACK
        """;

    public static final String VERTEX_GREEDY="""
        layout(std430,binding=7) readonly buffer TerrainQuads { uvec4 words4[]; };
        // FACE
        // VARYINGS
        vec3 normU8(uint v) {
            vec3 f=vec3(v&255u,(v>>8u)&255u,(v>>16u)&255u);
            precise vec3 hi=f*uintBitsToFloat(0x3b808000u);
            precise vec3 lo=f*uintBitsToFloat(0x33808081u);
            precise vec3 r=hi+lo;
            return r;
        }
        vec3 normS8(uint v) {
            ivec3 s=bitfieldExtract(ivec3(int(v),int(v>>8u),int(v>>16u)),0,8);
            vec3 f=vec3(s);
            precise vec3 hi=f*uintBitsToFloat(0x3c010200u);
            precise vec3 lo=f*uintBitsToFloat(0x31810204u);
            precise vec3 r=hi+lo;
            return max(vec3(-1.0),r);
        }
        uvec3 xyz(uint b) { return uvec3(b,b>>8u,b>>4u)&15u; }
        uvec3 corner(uint b) { return uvec3(b,b>>1u,b>>2u)&1u; }
        void main() {
            vec3 qPos=aPos, qColor=aColor, qNormal=aNormal;
            vec2 qLightShade=aLightShade, qUV=aUV;
            // DEFAULT
            uint address=uint(gl_BaseInstanceARB);
            if (address!=0u) {
                uint base4=(address&0x00ffffffu)-1u;
                uint i,k;
                if ((address&0x20000000u)!=0u) {
                    i=uint(gl_VertexID)>>2u;
                    k=uint(gl_VertexID)&3u;
                } else {
                    uint v=uint(gl_VertexID)%6u;
                    i=uint(gl_VertexID)/6u;
                    k=v<3u?v:(v==3u?0u:v-2u);
                }
                if ((address&0x40000000u)!=0u) {
                    uvec4 desc=words4[base4+i];
                    if ((desc.x&0x80000000u)==0u) {
                        uvec4 attr=words4[base4+desc.y+k];
                        qPos=vec3((uvec3(desc.x,desc.x>>10u,desc.x>>20u)&1023u)+corner(attr.y>>16u));
                        qColor=normU8(attr.x);
                        qNormal=normS8((attr.x>>24u)|(attr.y<<8u));
                        qUV=uintBitsToFloat(attr.zw);
                        qLightShade=vec2((desc.z>>(k*8u))&255u,(desc.w>>(k*8u))&255u);
                    } else {
                        uint p4=base4+desc.y;
                        uvec3 pb=k==0u ? words4[p4].xyz
                                : k==1u ? uvec3(words4[p4].w,words4[p4+1u].xy)
                                : k==2u ? uvec3(words4[p4+1u].zw,words4[p4+2u].x)
                                : words4[p4+2u].yzw;
                        uvec4 attr=words4[p4+3u+k];
                        qPos=uintBitsToFloat(pb);
                        qColor=normU8(attr.x);
                        qNormal=normS8((attr.x>>24u)|(attr.y<<8u));
                        qUV=uintBitsToFloat(attr.zw);
                        qLightShade=vec2((attr.y>>16u)&255u,attr.y>>24u);
                    }
                } else if ((address&0x80000000u)==0u) {
                    uvec4 hdr=words4[base4];
                    uvec4 rec=words4[base4+hdr.w+i];
                    uint key=rec.x;
                    uvec3 origin=hdr.xyz+xyz(key);
                    uvec3 extent=1u+xyz(rec.z);
                    uint tBase=base4+1u+24u*(((key>>12u)&255u)-1u)+4u*((key>>20u)&7u);
                    uvec4 tmpl=words4[tBase+k];
                    uint bits=tmpl.z;
                    // REJECT
                    qPos=vec3(origin+corner(bits>>(3u*k))*extent);
                    qNormal=normS8(tmpl.w);
                    qColor=vec3(1.0);
                    qLightShade=vec2((1u+((key>>(23u+2u*k))&3u))*255u/4u,(rec.y>>(8u*k))&255u);
                    qUV=uintBitsToFloat(tmpl.xy);
                    // TILE
                } else {
                    uint p4=base4+7u*i;
                    uvec3 pb=k==0u ? words4[p4].xyz
                            : k==1u ? uvec3(words4[p4].w,words4[p4+1u].xy)
                            : k==2u ? uvec3(words4[p4+1u].zw,words4[p4+2u].x)
                            : words4[p4+2u].yzw;
                    uvec4 attr=words4[p4+3u+k];
                    qPos=uintBitsToFloat(pb);
                    qColor=normU8(attr.x);
                    qNormal=normS8((attr.x>>24u)|(attr.y<<8u));
                    qUV=uintBitsToFloat(attr.zw);
                    qLightShade=vec2((attr.y>>16u)&255u,attr.y>>24u);
                }
            }
            // FALLBACK
        """;

    // Test winding after projection. Keep eye-plane intersections, near-edge-on
    // faces and degenerate input. Both triangles must be back facing.
    public static final String FACE="""
        uniform bool discardBackfaces;
        bool back(vec2 a,vec2 b,vec2 c) {
            vec2 u=b-a,v=c-a;
            return u.x*v.y-u.y*v.x < -0.0001*(length(u)+length(v)+0.01);
        }
        """;
    public static final String REJECT="""
        if (discardBackfaces) {
            mat4 m=matrices.projection*matrices.view*model;
            vec4 a=m*vec4(vec3(origin+corner(bits)),1);
            vec4 b=m*vec4(vec3(origin+corner(bits>>3u)),1);
            vec4 c=m*vec4(vec3(origin+corner(bits>>6u)),1);
            vec4 d=m*vec4(vec3(origin+corner(bits>>9u)),1);
            if (min(min(a.w,b.w),min(c.w,d.w))>0.1 &&
                    back(a.xy/a.w,b.xy/b.w,c.xy/c.w) && back(a.xy/a.w,c.xy/c.w,d.xy/d.w)) {
                gl_Position=vec4(0,0,2,1);
                return;
            }
        }
        """;
    public static final String REJECT_GREEDY="""
        if (discardBackfaces) {
            mat4 m=matrices.projection*matrices.view*model;
            vec4 a=m*vec4(vec3(origin+corner(bits)*extent),1);
            vec4 b=m*vec4(vec3(origin+corner(bits>>3u)*extent),1);
            vec4 c=m*vec4(vec3(origin+corner(bits>>6u)*extent),1);
            vec4 d=m*vec4(vec3(origin+corner(bits>>9u)*extent),1);
            if (min(min(a.w,b.w),min(c.w,d.w))>0.1 &&
                    back(a.xy/a.w,b.xy/b.w,c.xy/c.w) && back(a.xy/a.w,c.xy/c.w,d.xy/d.w)) {
                gl_Position=vec4(0,0,2,1);
                return;
            }
        }
        """;

    public static final String TILE="""
        if (rec.z!=0u) {
            vec3 size=vec3(extent), first=vec3(corner(bits));
            float w=dot(abs(vec3(corner(bits>>9u))-first),size);
            float h=dot(abs(vec3(corner(bits>>3u))-first),size);
            repeatUV=vec2(k>=2u?w:0.0,(k==1u||k==2u)?h:0.0);
            vec2 uv0=uintBitsToFloat(words4[tBase].xy);
            vec2 uv2=uintBitsToFloat(words4[tBase+2u].xy);
            atlas=vec4(uv0,uv2-uv0);
        }
        """;
    public static final String FRAGMENT="""
        in vec2 repeatUV;
        flat in vec4 atlas;
        vec4 atlasSample(sampler2D source) {
            vec2 dx=dFdx(repeatUV)*atlas.zw,dy=dFdy(repeatUV)*atlas.zw;
            if (atlas.z==0.0 && atlas.w==0.0) return texture(source,TexCoord);
            return textureGrad(source,atlas.xy+fract(repeatUV)*atlas.zw,dx,dy);
        }
        """;

}
