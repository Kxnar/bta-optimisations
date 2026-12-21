package dev.kxnar.bta.vk;

import java.nio.*;
import java.util.*;
import java.util.regex.*;
import org.lwjgl.system.*;
import org.lwjgl.vulkan.*;
import dev.kxnar.bta.mesh.Backend;
import dev.kxnar.bta.mesh.QuadShader;
import dev.kxnar.bta.mesh.TerrainPackets;
import static org.lwjgl.util.shaderc.Shaderc.*;
import static org.lwjgl.vulkan.VK13.*;
import static dev.kxnar.bta.vk.Device.*;

/** A linked BTA program owns a std140 parameter block and immutable SPIR-V stages. */
final class Program {
    static final class Stage {
        final int kind;
        String text;
        Stage(int kind) { this.kind=kind; }
    }
    static final Pattern UNIFORM=Pattern.compile("(?m)^\\s*uniform\\s+(\\w+)\\s+(\\w+)\\s*;");
    static final Pattern INPUT=Pattern.compile("layout\\s*\\(location\\s*=\\s*(\\d+)\\)\\s+in\\s+\\w+\\s+\\w+");
    static final String[] BLOCKS={"Matrices","FogState","Bones"};
    static long compiler,options;
    final ArrayList<Stage> stages=new ArrayList<>();
    final long[] modules=new long[3];
    long tableModule;
    PostVariant neutral;
    Materials material;
    Pipeline.Key lastKey;
    long lastHandle;
    final int[] bindings=new int[3];
    final boolean[] blocks=new boolean[3];
    final int[] units=new int[8];
    final HashMap<String,Integer> locations=new HashMap<>();
    final ByteBuffer data=ByteBuffer.allocate(2048).order(ByteOrder.nativeOrder());
    int bytes,samplers,attributes,clipKind,modelAt,zAt;
    // The mapped ring can be write-combined. Compare against a CPU copy,
    // never read it back from the GPU allocation. Compare raw bits, including
    // padding, signed zeros and NaNs. Offsets expire at every submission.
    private final byte[] previous=new byte[data.capacity()];
    private long uploaded=-1;
    boolean dirty;
    int parameters() {
        if (uploaded!=gpu.sent || dirty && !Arrays.equals(previous,0,bytes,data.array(),0,bytes)) {
            parameterOffset=gpu.reserve(bytes,gpu.alignment);
            gpu.slot.arena.mapped.put(parameterOffset,data,0,bytes);
            System.arraycopy(data.array(),0,previous,0,bytes);
            uploaded=gpu.sent;
        }
        dirty=false;
        return parameterOffset;
    }
    int parameterOffset;
    boolean terrain,vertexIdentity;
    String name="";

    static void init() {
        compiler=shaderc_compiler_initialize();
        options=shaderc_compile_options_initialize();
        need(compiler!=0 && options!=0,"shaderc unavailable");
        shaderc_compile_options_set_target_env(options,shaderc_target_env_vulkan,shaderc_env_version_vulkan_1_2);
        shaderc_compile_options_set_auto_map_locations(options,true);
        gpu.cleanup.push(()->{ shaderc_compile_options_release(options); shaderc_compiler_release(compiler); });
    }

    void link() {
        // Assign named varying locations across stages. Some fragment programs
        // consume only a subset of the vertex outputs.
        var varying=new HashMap<String,Integer>();
        Pattern fields=Pattern.compile("(?m)^(in|out) (vec[234]|float|int) (\\w+);");
        StringBuilder header=new StringBuilder("#version 450\nlayout(std140,binding=0) uniform Parameters {\n");
        for (var stage:stages) {
            if (stage.kind==35633 && stage.text.contains("aLightShade")) terrain=true;
            var m=UNIFORM.matcher(stage.text);
            while (m.find()) {
                String type=m.group(1),key=m.group(2);
                if (locations.containsKey(key)) continue;
                if (type.equals("sampler2D")) {
                    locations.put(key,4096+samplers++);
                } else {
                    locations.put(key,bytes);
                    header.append("layout(offset=").append(bytes).append(") ").append(type).append(' ').append(key.equals("texture") ? "btaTextureMatrix" : key).append(";\n");
                    bytes+=type.equals("mat4") ? 64 : 16;
                }
            }
        }
        for (var stage:stages) if (stage.kind==35633) clipKind=SceneVisibility.identify(stage.text);
        modelAt=locations.getOrDefault("model",-1);
        zAt=locations.getOrDefault("uZ",-1);
        material=new Materials(this);
        if (bytes==0) { header.append("vec4 unused;\n"); bytes=16; }
        header.append("};\n");
        for (var stage:stages) {
            vertexIdentity|=stage.text.contains("gl_Vertex") || stage.text.contains("gl_Primitive")
                    || stage.text.contains("gl_Draw") || stage.text.contains("gl_Base");
            String src=stage.text.replaceFirst("(?m)^#version[^\\n]*","").replace("gl_VertexID","gl_VertexIndex")
                    .replace("gl_InstanceID","gl_InstanceIndex");
            src=UNIFORM.matcher(src).replaceAll(m->m.group(1).equals("sampler2D")
                    ? "\nlayout(binding="+(locations.get(m.group(2))-4096+4)+") uniform sampler2D "+m.group(2)+";" : "\n");
            src=src.replaceAll("\\btexture\\b(?!\\s*\\()","btaTextureMatrix");
            for (int i=0;i<3;i++) {
                String tag="layout (std140) uniform "+BLOCKS[i];
                if (src.contains(tag)) {
                    blocks[i]=true;
                    src=src.replace(tag,"layout(std140,binding="+(i+1)+") uniform "+BLOCKS[i]);
                }
            }
            int slot=switch(stage.kind) {
                case 35633 -> 0; case 35632 -> 1; case 36313 -> 2; default -> throw new IllegalStateException("stage");
            };
            if (Swapchain.DIRECT && slot==1 && src.contains("gl_FragCoord.xy")) {
                src="layout(push_constant) uniform ScreenOrigin { float btaHeight; };\n"+
                        src.replace("gl_FragCoord.xy","vec2(gl_FragCoord.x,btaHeight>0.0?btaHeight-gl_FragCoord.y:gl_FragCoord.y)");
            }
            if (slot==0) {
                // BTA stores two floats at byte 18. Fetch aligned words and
                // reconstruct them exactly, without requiring unaligned VK input.
                if (src.contains("aLightShade")) {
                    src=src.replaceAll("(?m)^layout \\(location = [1-4]\\) in [^;]+;","")
                        .replace("void main() {","layout(location=1) in uvec4 attributes;\nvoid main() {");
                    src=TerrainPackets.ENABLED ? packed(src) : src.replace("void main() {","void main() {\n"+RAW);
                }
                var in=INPUT.matcher(src);
                while (in.find()) attributes|=1<<Integer.parseInt(in.group(1));
                name=terrain?"terrain":src.contains("aConfig")?"font":src.contains("abone")?"entity":src.contains("aScale")?"particle":"draw";
            }
            if (slot==1 && terrain && TerrainPackets.ENABLED && Backend.GREEDY) {
                src=src.replace("void main() {",QuadShader.FRAGMENT
                        .replace("in vec2 repeatUV;","layout(location=12) in vec2 repeatUV;")
                        .replace("flat in vec4 atlas;","layout(location=13) flat in vec4 atlas;")+"void main() {");
                for (String sampler:new String[]{"colortex","emissivetex","colormasktex"})
                    src=src.replace("texture("+sampler+", TexCoord)","atlasSample("+sampler+")");
            }
            if (stages.size()==2) src=fields.matcher(src).replaceAll(m->{
                boolean vertexOut=slot==0 && m.group(1).equals("out");
                boolean fragmentIn=slot==1 && m.group(1).equals("in");
                if (!vertexOut && !fragmentIn) return m.group();
                int index=varying.computeIfAbsent(m.group(3),key->varying.size());
                return "layout(location="+index+") "+m.group();
            });
            try (var s=MemoryStack.stackPush()) {
                modules[slot]=ShaderCache.module(s,header+src,slot==0?shaderc_vertex_shader:
                        slot==1?shaderc_fragment_shader:shaderc_geometry_shader,"bta");
                if (slot==1) neutral=PostVariant.link(s,this,stage.text,header+src);
                // Pure corner-table batches need no raw VBO fetches. Preserve
                // the original descriptor, index, shader math and all varyings.
                if (slot==0 && terrain && TerrainPackets.ENABLED && !Backend.GREEDY
                        && !Boolean.getBoolean("btaopt.disable.tableShader")) {
                    String table=src.replace("layout (location = 0) in vec3 aPos;","")
                            .replace("layout(location=1) in uvec4 attributes;","")
                            .replace(FALLBACK,"")
                            .replace("uint address=uint(gl_InstanceIndex);","uint address=uint(gl_InstanceIndex)|0x40000000u;");
                    if (!INPUT.matcher(table).find() && !table.contains("attributes"))
                        tableModule=ShaderCache.module(s,header+table,shaderc_vertex_shader,"table");
                }
            }
        }
    }

    private static final String RAW="""
        vec3 aColor=vec3(uvec3(attributes.x,attributes.x>>8,attributes.x>>16)&255u)/255.0;
        uint normal=(attributes.x>>24)|(attributes.y<<8);
        vec3 aNormal=unpackSnorm4x8(normal).xyz;
        vec2 aUV=uintBitsToFloat((attributes.yz>>16)|(attributes.zw<<16));
        vec2 aLightShade=vec2((attributes.w>>16)&255u,attributes.w>>24);
        """;

    private static final String FALLBACK="else {\n"+RAW+
            "qPos=aPos;qColor=aColor;qNormal=aNormal;qLightShade=aLightShade;qUV=aUV; }";

    private static String packed(String src) {
        String main="void main() {";
        int start=src.indexOf(main);
        String code=src.substring(start+main.length());
        for (String name:new String[]{"Pos","Normal","Color","LightShade","UV"})
            code=code.replace("a"+name,"q"+name);
        String unpack=(Backend.GREEDY?QuadShader.VERTEX_GREEDY:QuadShader.VERTEX)
                .replace("binding=7","binding=12")
                .replace("uniform vec4 uEyeCull;","const vec4 uEyeCull=vec4(0);")
                .replace("gl_BaseInstanceARB","gl_InstanceIndex").replace("gl_VertexID","gl_VertexIndex")
                .replace("vec3 qPos=aPos, qColor=aColor, qNormal=aNormal;","vec3 qPos,qColor,qNormal;")
                .replace("vec2 qLightShade=aLightShade, qUV=aUV;","vec2 qLightShade,qUV;")
                .replace("// FALLBACK",FALLBACK);
        if (Backend.GREEDY) unpack=unpack
                .replace("// VARYINGS","layout(location=12) out vec2 repeatUV; layout(location=13) flat out vec4 atlas;")
                .replace("// DEFAULT","repeatUV=vec2(0); atlas=vec4(0);")
                .replace("// TILE",QuadShader.TILE);
        return src.substring(0,start)+unpack+code;
    }

    void release() {
        if (neutral!=null) vkDestroyShaderModule(gpu.dev,neutral.module,null);
        if (tableModule!=0) vkDestroyShaderModule(gpu.dev,tableModule,null);
        for (long module:modules) if (module!=0) vkDestroyShaderModule(gpu.dev,module,null);
    }
}
