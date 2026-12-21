package dev.kxnar.bta.mesh;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import static org.lwjgl.opengl.GL45.*;

/** Specialise only the two pinned runtime sources. Keep the installed lighting, fog
 * and alpha functions, uniform locations managed by BTA, and the original VAO inputs. */
public final class DrawShaders {
    private DrawShaders() {}
    private static boolean matches(String source,String hash) {
        try {
            return hash.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(source.strip().getBytes(StandardCharsets.UTF_8))));
        } catch (java.security.NoSuchAlgorithmException missing) { return false; }
    }

    public static boolean install(int vertex,int fragment,String vs,String fs) {
        if (!Backend.supported()) {
            if (Backend.AUDIT) System.out.println("RESIDENT unsupported, stock terrain");
            return false;
        }
        if (!matches(vs,"95276fb48a46e0a6217b20b396f77a1291dd4685dc7a9ef452da642709cb5849")
                || !matches(fs,"060f16b14daa23bc4b0aefe7fdd2cd61ca2d814cca75e0a29f342ea74927f4eb"))
            return false;
        String header="#version 450 core\n#extension GL_ARB_shader_draw_parameters : require\n";
        String main="void main() {";
        int offset=vs.indexOf(main);
        String code=vs.substring(offset+main.length());
        for (String name:new String[]{"Pos","Normal","Color","LightShade","UV"})
            code=code.replace("a"+name,"q"+name);
        String vertexBody=Backend.GREEDY ? VERTEX_GREEDY : VERTEX;
        if (!ResidentTerrain.NATIVE && !Backend.INTEROP) {
            vertexBody=vertexBody
                    .replace("vec3 qPos=aPos, qColor=aColor, qNormal=aNormal;","vec3 qPos, qColor, qNormal;")
                    .replace("vec2 qLightShade=aLightShade, qUV=aUV;","vec2 qLightShade, qUV;")
                    .replace("// FALLBACK","else { qPos=aPos; qColor=aColor; qNormal=aNormal; qLightShade=aLightShade; qUV=aUV; }");
        }
        vs=vs.substring(0,offset).replace("#version 410 core",header)+vertexBody+code;
        fs=fs.replace("#version 410 core","#version 450 core");
        if (Boolean.getBoolean("btaopt.directional")) {
            vs=vs.replace("// FACE",FACE).replace("// REJECT",Backend.GREEDY ? REJECT_GREEDY : REJECT);
        }
        if (Backend.GREEDY) {
            vs=vs.replace("// VARYINGS","out vec2 repeatUV; flat out vec4 atlas;")
                    .replace("// DEFAULT","repeatUV=vec2(0); atlas=vec4(0);")
                    .replace("// TILE",TILE);
            fs=fs.replace(main,FRAGMENT+main);
            for (String sampler:new String[]{"colortex","emissivetex","colormasktex"})
                fs=fs.replace("texture("+sampler+", TexCoord)","atlasSample("+sampler+")");
        }
        int check=program(new int[]{GL_VERTEX_SHADER,GL_FRAGMENT_SHADER},vs,fs);
        if (check==0) return false;
        glDeleteProgram(check);
        VulkanReplay.sources(vs,fs);
        if (Backend.INTEROP) LiveTerrain.sources(vs,fs);
        glShaderSource(vertex,vs);
        glShaderSource(fragment,fs);
        return true;
    }

    static int program(int[] types,String... sources) {
        int program=glCreateProgram();
        if (program==0) return 0;
        boolean ok=false;
        try {
            for (int i=0;i<types.length;i++) {
                int shader=glCreateShader(types[i]);
                if (shader==0) return 0;
                try {
                    glShaderSource(shader,sources[i]);
                    glCompileShader(shader);
                    if (glGetShaderi(shader,GL_COMPILE_STATUS)==0) {
                        System.err.println("Terrain shader: "+glGetShaderInfoLog(shader));
                        return 0;
                    }
                    glAttachShader(program,shader);
                } finally { glDeleteShader(shader); }
            }
            glLinkProgram(program);
            if (glGetProgrami(program,GL_LINK_STATUS)==0) {
                System.err.println("Terrain link: "+glGetProgramInfoLog(program));
                return 0;
            }
            ok=true;
            return program;
        } finally { if (!ok) glDeleteProgram(program); }
    }

    // X Z Y nibbles match the CPU halo walk. Bit 29 marks indexed quad draws (4 verts/quad),
    // bit 30 selects CornerTable, bit 31 selects free-form. Zero selects stock VAO fallback.
    private static final String VERTEX="""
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

    private static final String VERTEX_GREEDY="""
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
    private static final String FACE="""
        uniform bool discardBackfaces;
        bool back(vec2 a,vec2 b,vec2 c) {
            vec2 u=b-a,v=c-a;
            return u.x*v.y-u.y*v.x < -0.0001*(length(u)+length(v)+0.01);
        }
        """;
    private static final String REJECT="""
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
    private static final String REJECT_GREEDY="""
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

    private static final String TILE="""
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
    private static final String FRAGMENT="""
        in vec2 repeatUV;
        flat in vec4 atlas;
        vec4 atlasSample(sampler2D source) {
            vec2 dx=dFdx(repeatUV)*atlas.zw,dy=dFdy(repeatUV)*atlas.zw;
            if (atlas.z==0.0 && atlas.w==0.0) return texture(source,TexCoord);
            return textureGrad(source,atlas.xy+fract(repeatUV)*atlas.zw,dx,dy);
        }
        """;

    static final String COMMANDS="""
        #version 450 core
        layout(local_size_x=64) in;
        layout(std430,binding=5) readonly buffer Candidates { uvec4 range[]; };
        layout(std430,binding=6) writeonly buffer Commands { uint draw[]; };
        layout(location=0) uniform uint size;
        layout(location=1) uniform uint indexed;
        layout(location=2) uniform vec3 eye;
        layout(location=3) uniform uint cull;
        layout(location=4) uniform vec4 planes[6];
        void main() {
            uint i=gl_GlobalInvocationID.x;
            if (i>=size) return;
            uvec4 r=range[i];
            if (indexed!=0u) {
                uint count=r.y;
                if (cull!=0u && (r.w&(1u<<22u))!=0u) {
                    vec3 bmin=vec3(float(r.x&1023u),float((r.x>>10u)&511u),float((r.x>>19u)&1023u));
                    vec3 bmax=bmin+vec3(float(r.w&31u),float((r.w>>5u)&31u),float((r.w>>10u)&31u));
                    bool outside=false;
                    for (int p=0;p<6;p++) {
                        vec4 pl=planes[p];
                        vec3 pv=vec3(pl.x>=0.0 ? bmax.x : bmin.x,
                                     pl.y>=0.0 ? bmax.y : bmin.y,
                                     pl.z>=0.0 ? bmax.z : bmin.z);
                        if (dot(pl.xyz,pv)+pl.w < -1.0) { outside=true; break; }
                    }
                    if (!outside && (cull&2u)!=0u) {
                        uint mask=(r.w>>15u)&127u;
                        if ((mask&64u)==0u) {
                            bool anyVis=((mask&1u)!=0u && eye.x<=bmax.x+0.5)
                                     || ((mask&2u)!=0u && eye.x>=bmin.x-0.5)
                                     || ((mask&4u)!=0u && eye.y<=bmax.y+0.5)
                                     || ((mask&8u)!=0u && eye.y>=bmin.y-0.5)
                                     || ((mask&16u)!=0u && eye.z<=bmax.z+0.5)
                                     || ((mask&32u)!=0u && eye.z>=bmin.z-0.5);
                            if (!anyVis) outside=true;
                        }
                    }
                    if (outside) count=0u;
                }
                uint p=i*5u;
                draw[p]=count;
                draw[p+1u]=1u;
                draw[p+2u]=0u;
                draw[p+3u]=0u;
                draw[p+4u]=r.z|0x20000000u;
            } else {
                uint p=i*4u;
                draw[p]=r.y;
                draw[p+1u]=1u;
                draw[p+2u]=r.z==0u ? r.x : 0u;
                draw[p+3u]=r.z;
            }
        }
        """;
}
