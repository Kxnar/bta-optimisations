package dev.kxnar.bta.vk;

import java.nio.*;
import java.util.*;
import java.util.regex.*;
import org.lwjgl.system.*;
import org.lwjgl.vulkan.*;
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
    final int[] bindings=new int[3];
    final boolean[] blocks=new boolean[3];
    final int[] units=new int[8];
    final HashMap<String,Integer> locations=new HashMap<>();
    final ByteBuffer data=ByteBuffer.allocate(2048).order(ByteOrder.nativeOrder());
    int bytes,samplers,attributes;
    long uploaded=-1;
    int parameterOffset;
    boolean terrain;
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
        if (bytes==0) { header.append("vec4 unused;\n"); bytes=16; }
        header.append("};\n");
        for (var stage:stages) {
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
            if (slot==0) {
                // BTA stores two floats at byte 18. Fetch aligned words and
                // reconstruct them exactly, without requiring unaligned VK input.
                if (src.contains("aLightShade")) {
                    src=src.replaceAll("(?m)^layout \\(location = [1-4]\\) in [^;]+;","")
                        .replace("void main() {","""
                            layout(location=1) in uvec4 attributes;
                            void main() {
                                vec3 aColor=vec3(uvec3(attributes.x,attributes.x>>8,attributes.x>>16)&255u)/255.0;
                                uint normal=(attributes.x>>24)|(attributes.y<<8);
                                vec3 aNormal=unpackSnorm4x8(normal).xyz;
                                vec2 aUV=uintBitsToFloat((attributes.yz>>16)|(attributes.zw<<16));
                                vec2 aLightShade=vec2((attributes.w>>16)&255u,attributes.w>>24);
                            """);
                }
                var in=INPUT.matcher(src);
                while (in.find()) attributes|=1<<Integer.parseInt(in.group(1));
                terrain=src.contains("aLightShade");
                name=terrain?"terrain":src.contains("aConfig")?"font":src.contains("abone")?"entity":src.contains("aScale")?"particle":"draw";
            }
            if (stages.size()==2) src=fields.matcher(src).replaceAll(m->{
                boolean vertexOut=slot==0 && m.group(1).equals("out");
                boolean fragmentIn=slot==1 && m.group(1).equals("in");
                if (!vertexOut && !fragmentIn) return m.group();
                int index=varying.computeIfAbsent(m.group(3),key->varying.size());
                return "layout(location="+index+") "+m.group();
            });
            long result=shaderc_compile_into_spv(compiler,header+src,slot==0?shaderc_vertex_shader:
                    slot==1?shaderc_fragment_shader:shaderc_geometry_shader,"bta","main",options);
            need(result!=0,"shaderc");
            try (var s=MemoryStack.stackPush()) {
                need(shaderc_result_get_compilation_status(result)==shaderc_compilation_status_success,
                        shaderc_result_get_error_message(result));
                var out=s.mallocLong(1);
                check(vkCreateShaderModule(gpu.dev,VkShaderModuleCreateInfo.calloc(s).sType$Default()
                        .pCode(shaderc_result_get_bytes(result)),null,out));
                modules[slot]=out.get(0);
            } finally { shaderc_result_release(result); }
        }
    }

    void release() {
        for (long module:modules) if (module!=0) vkDestroyShaderModule(gpu.dev,module,null);
    }
}
