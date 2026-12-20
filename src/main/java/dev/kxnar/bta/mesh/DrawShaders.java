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
        vs=vs.substring(0,offset).replace("#version 410 core",header)+VERTEX+code;
        fs=fs.replace("#version 410 core","#version 450 core");
        if (Boolean.getBoolean("btaopt.directional")) {
            vs=vs.replace("// FACE",FACE).replace("// REJECT",REJECT);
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

    // X Z Y nibbles match the CPU halo walk. The high bit of baseInstance selects
    // free-form corners. Zero selects ordinary vertices, including on fallback.
    private static final String VERTEX="""
        layout(std430,binding=7) readonly buffer TerrainQuads { uint words[]; };
        // FACE
        // VARYINGS
        vec3 normalizedBytes(uint v,uint table) {
            return uintBitsToFloat(uvec3(words[table+(v&255u)],words[table+((v>>8u)&255u)],words[table+((v>>16u)&255u)]));
        }
        vec2 uvAt(uint i) { return uintBitsToFloat(uvec2(words[i],words[i+1u])); }
        uvec3 xyz(uint b) { return uvec3(b,b>>8u,b>>4u)&15u; }
        uvec3 corner(uint b) { return uvec3(b,b>>1u,b>>2u)&1u; }
        void main() {
            vec3 qPos=aPos, qColor=aColor, qNormal=aNormal;
            vec2 qLightShade=aLightShade, qUV=aUV;
            // DEFAULT
            uint address=uint(gl_BaseInstanceARB);
            if (address!=0u) {
                uint base=(address&0x3fffffffu)-1u;
                uint i=uint(gl_VertexID)/6u;
                uint v=uint(gl_VertexID)%6u;
                uint k=v<3u?v:(v==3u?0u:v-2u);
                uint descriptor=base+4u*i;
                bool table=(address&0x40000000u)!=0u;
                if (table && (words[descriptor]&0x80000000u)==0u) {
                    uint pos=words[descriptor],p=base+words[descriptor+1u]+4u*k;
                    uint c=words[p],a=words[p+1u];
                    qPos=vec3((uvec3(pos,pos>>10u,pos>>20u)&1023u)+corner(a>>16u));
                    qColor=normalizedBytes(c,0u);
                    qNormal=normalizedBytes((c>>24u)|(a<<8u),256u);
                    qUV=uvAt(p+2u);
                    qLightShade=vec2((words[descriptor+2u]>>(k*8u))&255u,(words[descriptor+3u]>>(k*8u))&255u);
                } else if (table || (address&0x80000000u)!=0u) {
                    uint p=base+(table ? words[descriptor+1u] : i*28u)+k*7u;
                    qPos=uintBitsToFloat(uvec3(words[p],words[p+1u],words[p+2u]));
                    uint c=words[p+3u],a=words[p+4u],b=words[p+5u],d=words[p+6u];
                    qColor=normalizedBytes(c,0u);
                    qNormal=normalizedBytes((c>>24u)|(a<<8u),256u);
                    qUV=uintBitsToFloat(uvec2((a>>16u)|(b<<16u),(b>>16u)|(d<<16u)));
                    qLightShade=vec2((d>>16u)&255u,d>>24u);
                } else {
                    uint path=words[base+5u];
                    uint tile=path==0u ? i : words[base+path+i];
                    uint p=base+words[base+4u]+4u*(tile&65535u);
                    uint key=words[p], f=base+words[p+3u], bits=words[f+8u];
                    uvec3 origin=uvec3(words[base],words[base+1u],words[base+2u])+xyz(key);
                    origin+=xyz(tile>>16u);
                    uvec3 extent=path==0u ? 1u+xyz(words[p+2u]) : uvec3(1u);
                    // REJECT
                    qPos=vec3(origin+corner(bits>>(3u*k))*extent);
                    qNormal=normalizedBytes(words[f+9u],256u);
                    qColor=vec3(1);
                    qLightShade=vec2((1u+((key>>(23u+2u*k))&3u))*255u/4u,(words[p+1u]>>(8u*k))&255u);
                    qUV=uvAt(f+2u*k);
                    // TILE
                }
            }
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
        if (words[p+2u]!=0u) {
            vec3 size=vec3(extent), first=vec3(corner(bits));
            float w=dot(abs(vec3(corner(bits>>9u))-first),size);
            float h=dot(abs(vec3(corner(bits>>3u))-first),size);
            repeatUV=vec2(k>=2u?w:0.0,(k==1u||k==2u)?h:0.0);
            atlas=vec4(uvAt(f),uvAt(f+4u)-uvAt(f));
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
        layout(std430,binding=6) writeonly buffer Commands { uvec4 draw[]; };
        layout(location=0) uniform uint size;
        void main() {
            uint i=gl_GlobalInvocationID.x;
            if (i>=size) return;
            uvec4 r=range[i];
            draw[i]=uvec4(r.y,1u,r.x,r.z);
        }
        """;
}
