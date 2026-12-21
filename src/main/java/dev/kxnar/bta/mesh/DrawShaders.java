package dev.kxnar.bta.mesh;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import static org.lwjgl.opengl.GL45.*;
import static dev.kxnar.bta.mesh.QuadShader.*;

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
