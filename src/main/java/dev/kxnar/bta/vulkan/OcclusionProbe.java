package dev.kxnar.bta.vulkan;

import static org.lwjgl.util.shaderc.Shaderc.*;

import org.lwjgl.system.MemoryStack;

/**
 * Draws the outer box of a section without a trace in the image. A box with a
 * visible pixel lets that section's commands through and sets a bit for the CPU.
 */
final class OcclusionProbe {
    private OcclusionProbe() {}
    /** Words per box: corner, size and sides, first command, number of commands, bit or -1, another command or 0. */
    static final int WORDS = 8;

    static ShaderProgram link(MemoryStack stack) {
        var program = new ShaderProgram();
        program.name = "probe";
        program.modules[ShaderProgram.VERTEX] = ShaderCache.module(
                stack, "#version 450\n" + TerrainShaders.BLOCK + VERTEX, shaderc_vertex_shader, "probe");
        String fragHead = "#version 450\n";
        String fragBody = PIXEL;
        if (VulkanDevice.gpu.subgroupVote) {
            fragHead += "#extension GL_KHR_shader_subgroup_basic : enable\n"
                    + "#extension GL_KHR_shader_subgroup_vote : enable\n";
            fragBody = fragBody.replace(
                    "void main() {\n",
                    "void main() {\n            if (subgroupAllEqual(what.z) && !subgroupElect()) return;\n");
        }
        program.modules[ShaderProgram.FRAGMENT] =
                ShaderCache.module(stack, fragHead + TerrainShaders.BLOCK + fragBody, shaderc_fragment_shader, "probe");
        return program;
    }

    private static final String VERTEX = """
        layout(std430,binding=13) readonly buffer Lists { uint words[]; };
        layout(location=0) flat out uvec4 what;
        void main() {
            uint quad=uint(gl_VertexIndex)>>2u,side=quad%3u,k=uint(gl_VertexIndex)&3u;
            uint at=uint(gl_InstanceIndex)+8u*(quad/3u),size=words[at+3u],face=size>>(24u+2u*side)&3u;
            vec3 low=uintBitsToFloat(uvec3(words[at],words[at+1u],words[at+2u]))-1.0/64.0;
            vec3 high=low+vec3(uvec3(size,size>>8u,size>>16u)&255u)+1.0/32.0;
            what=uvec4(words[at+4u],words[at+5u],words[at+6u],words[at+7u]);
            // The side that faces the eye, if one does.
            uint u=(side+1u)%3u,v=(side+2u)%3u;
            vec3 pos;
            pos[side]=face==1u?low[side]:high[side];
            pos[u]=((k+1u)&2u)==0u?low[u]:high[u];
            pos[v]=(k&2u)==0u?low[v]:high[v];
            gl_Position=face==0u?vec4(2.0,2.0,0.0,1.0):matrix*vec4(pos,1.0);
        }
        """;
    private static final String PIXEL = """
        layout(early_fragment_tests) in;
        layout(std430,binding=13) buffer Lists { uint words[]; };
        layout(location=0) flat in uvec4 what;
        void main() {
            if ((what.y&0xc0000000u)!=0u) {
                uint at=what.z>>5u,bit=1u<<(what.z&31u);
                if ((words[at]&bit)==0u && (atomicOr(words[at],bit)&bit)==0u) {
                    bool isWater=(what.y&0x40000000u)!=0u;
                    uint cnt=what.y&0x3fffffffu;
                    uint dst=atomicAdd(words[isWater?waterCompact.y:countAt],cnt);
                    uint to=(isWater?waterCompact.x:compactAt)+dst*5u,from=what.x;
                    for (uint i=0u;i<cnt;i++) {
                        words[to]=words[from];
                        words[to+1u]=1u;
                        words[to+2u]=words[from+2u];
                        words[to+3u]=words[from+3u];
                        words[to+4u]=words[from+4u];
                        to+=5u; from+=5u;
                    }
                    if (what.w!=0u) words[what.w]=1u;
                }
                return;
            }
            if (what.y!=0u && words[what.x]==0u) {
                for (uint i=0u;i<what.y;i++) words[what.x+5u*i]=1u;
            }
            if (what.w!=0u && words[what.w]==0u) words[what.w]=1u;
            if (what.z==~0u) return;
            uint at=what.z>>5u,bit=1u<<(what.z&31u);
            if ((words[at]&bit)==0u) atomicOr(words[at],bit);
        }
        """;
}
