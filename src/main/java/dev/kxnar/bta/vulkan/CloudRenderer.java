package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.gpu;
import static org.lwjgl.util.shaderc.Shaderc.*;

import java.nio.ByteBuffer;
import java.util.Arrays;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.renderer.Shaders;
import net.minecraft.core.util.helper.Color;
import org.joml.Matrix4d;
import org.lwjgl.system.MemoryStack;

/**
 * BTA's fancy clouds in one pass. BTA draws a wall through every row of cells
 * across the whole sky and throws away what the texture leaves out, first for
 * depth and then for colour. From outside only the border of a cloud can be
 * seen, and the layer facing the camera is in front of all walls. So draw that
 * layer, then the borders from the nearest to the furthest.
 */
public final class CloudRenderer {
    private CloudRenderer() {}

    private static final String VERTEX = "5aa35060aed441cf6d53b684c9812311666e5dc9d60e329b37ce8c0435c190c4",
            FRAGMENT = "fa080e268d64ca715be96e56471e34222875bb9a75355b76bd609aaba6d579d1";
    private static final int SIZE = 192, CELLS = 256;
    private static ShaderProgram source;
    static ShaderProgram layer, walls;
    private static boolean known;

    private static VulkanTexture texture;
    private static int version, cellX, cellZ, radius;
    private static float cut;
    private static final byte[] solid = new byte[CELLS * CELLS];
    private static int[] mesh = new int[4096], unsorted = new int[4096], starts = new int[1];
    private static int count;
    private static final int[] list = new int[5];
    private static long meshes;

    static boolean link() {
        ShaderProgram p = OpenGlState.programs.get(Shaders.CLOUDS.id());
        if (p == null || p.modules[ShaderProgram.VERTEX] == 0) return false;
        if (p == source) return known;
        source = p;
        release();
        known = p.stages.size() == 2;
        for (var stage : p.stages)
            known &= TerrainShaders.digest(stage.source)
                    .equals(stage.index() == ShaderProgram.VERTEX ? VERTEX : FRAGMENT);
        if (!known) return false;
        int[] units = new int[8];
        units[0] = p.textureUnits[p.uniformLocations.get("colortex") - ShaderProgram.FIRST_TEXTURE];
        try (var stack = MemoryStack.stackPush()) {
            layer = program(stack, units, "#define LAYER\n");
            walls = program(stack, units, "");
        }
        return true;
    }

    private static ShaderProgram program(MemoryStack stack, int[] units, String define) {
        var program = new ShaderProgram(units);
        program.name = "clouds";
        program.uniformBytes = SIZE;
        program.textureCount = 1;
        program.packetModule = ShaderCache.module(
                stack, "#version 450\n" + define + BLOCK + VERTICES, shaderc_vertex_shader, "clouds");
        program.fragmentSource = "#version 450\n" + define + BLOCK + PIXELS;
        program.modules[ShaderProgram.FRAGMENT] =
                ShaderCache.module(stack, program.fragmentSource, shaderc_fragment_shader, "clouds");
        return program;
    }

    static void release() {
        for (var program : new ShaderProgram[] {layer, walls})
            if (program != null) {
                VulkanRenderer.pipelines.drop(program);
                program.release();
            }
        layer = walls = null;
    }

    /**
     * With BTA's model matrix, colour, blending and texture in place.
     * @param x,z the camera in cells, from 0 to 2048
     * @param above whether the camera is above the clouds. It must not be among them.
     * @return false if BTA's own way has to be used
     */
    public static boolean draw(float x, float z, int reach, boolean above) {
        if (PictureComparison.withoutShortcuts() || !link()) return false;
        var image = OpenGlState.textureOfUnit(layer.textureUnits[0]);
        if (image == null
                || image.id == 0
                || image.width != CELLS
                || image.height != CELLS
                || !image.isSampledExactly()
                || !image.repeats()) return false;
        if (source.uniforms.getInt(source.uniformLocations.get("isEyeInLiquid")) != 0) return true;
        float test = GLRenderer.getAlphaTest();
        int ix = (int) Math.floor(x), iz = (int) Math.floor(z);
        if (image != texture || image.version != version || test != cut) {
            read(image, test);
            radius = -1;
        }
        if (ix != cellX || iz != cellZ || reach != radius) build(ix, iz, reach);
        fill(layer.uniforms, x - ix, z - iz, ix & CELLS - 1, iz & CELLS - 1, reach, test);
        walls.uniforms.put(0, layer.uniforms, 0, SIZE);
        layer.uniformsChanged = walls.uniformsChanged = true;
        boolean cull = OpenGlState.culling;
        OpenGlState.culling = false;
        long arena = gpu.slot.arena.id;
        list[0] = 6;
        list[1] = 1;
        list[2] = list[3] = 0;
        list[4] = above ? 1 : 0;
        VulkanRenderer.draws.drawQuads(layer, arena, list, 1, 0);
        if (count > 0) {
            // Leave room for everything the draw itself needs, so that the words stay in this submission.
            gpu.ensure(count * 4 + 4096);
            int at = gpu.reserve(count * 4, 16);
            var out = gpu.slot.arena.mapped;
            for (int i = 0; i < count; i++) out.putInt(at + 4 * i, mesh[i]);
            list[0] = 6 * count;
            list[4] = 2 + (at >> 2);
            VulkanRenderer.draws.drawQuads(walls, gpu.slot.arena.id, list, 1, 0);
        }
        OpenGlState.culling = cull;
        return true;
    }

    private static void read(VulkanTexture image, float test) {
        if (image.opacity != null && image.opacity.isBinary && test > 0 && test <= 1) {
            for (int i = 0; i < CELLS * CELLS; i++) {
                solid[i] = (byte) (image.opacity.isHole(i % CELLS, i / CELLS) ? 0 : 1);
            }
        } else {
            var pixels = ByteBuffer.allocateDirect(4 * CELLS * CELLS);
            image.read(0, 0, 0, CELLS, CELLS, pixels);
            for (int i = 0; i < CELLS * CELLS; i++)
                solid[i] = (byte) ((pixels.get(4 * i + 3) & 255) / 255f < test ? 0 : 1);
        }
        texture = image;
        version = image.version;
        cut = test;
    }

    private static boolean cloud(int i, int j) {
        return solid[(j + cellZ & CELLS - 1) * CELLS + (i + cellX & CELLS - 1)] != 0;
    }

    private static void build(int ix, int iz, int reach) {
        cellX = ix;
        cellZ = iz;
        radius = reach;
        meshes++;
        // BTA's walls reach further than its layers to one side.
        int low = -(reach + 1) * 8, high = (reach + 2) * 8, edge = high - 8, n = 0;
        int rings = 2 * high + 1;
        if (starts.length < rings + 1) starts = new int[rings + 1];
        Arrays.fill(starts, 0);
        for (int j = low; j < high; j++)
            for (int i = low; i < high; i++) {
                if (!cloud(i, j)) continue;
                boolean open = i >= edge || j >= edge;
                if (n + 2 > unsorted.length) {
                    unsorted = Arrays.copyOf(unsorted, n * 2);
                    mesh = new int[n * 2];
                }
                int cell = i + 512 | j + 512 << 10, ring = Math.abs(i) + Math.abs(j);
                // Only the sides that face the camera's cell.
                if (i > 0 && (open || !cloud(i - 1, j))) {
                    unsorted[n++] = cell;
                    starts[ring + 1]++;
                } else if (i < 0 && (open || !cloud(i + 1, j))) {
                    unsorted[n++] = cell | 1 << 20;
                    starts[ring + 1]++;
                }
                if (j > 0 && (open || !cloud(i, j - 1))) {
                    unsorted[n++] = cell | 2 << 20;
                    starts[ring + 1]++;
                } else if (j < 0 && (open || !cloud(i, j + 1))) {
                    unsorted[n++] = cell | 3 << 20;
                    starts[ring + 1]++;
                }
            }
        for (int i = 0; i < rings; i++) starts[i + 1] += starts[i];
        for (int k = 0; k < n; k++) {
            int w = unsorted[k], ring = Math.abs((w & 1023) - 512) + Math.abs((w >> 10 & 1023) - 512);
            mesh[starts[ring]++] = w;
        }
        count = n;
    }

    private static final Matrix4d product = new Matrix4d(), part = new Matrix4d();
    private static final float[] cells = new float[16];

    private static void fill(ByteBuffer to, float fx, float fz, int ix, int iz, int reach, float test) {
        product.set(GLRenderer.projectionM4f())
                .mul(part.set(GLRenderer.viewM4f()))
                .mul(part.set(GLRenderer.modelM4f()));
        product.get(cells);
        for (int i = 0; i < 16; i++) to.putFloat(4 * i, cells[i]);
        GLRenderer.modelM4f().get(cells);
        for (int i = 0; i < 16; i++) to.putFloat(64 + 4 * i, cells[i]);
        int rgb = GLRenderer.getColor();
        to.putFloat(128, Color.redFromInt(rgb) / 255f)
                .putFloat(132, Color.greenFromInt(rgb) / 255f)
                .putFloat(136, Color.blueFromInt(rgb) / 255f)
                .putFloat(140, Color.alphaFromInt(rgb) / 255f);
        to.putFloat(144, fx).putFloat(148, fz).putFloat(152, ix).putFloat(156, iz);
        var fog = GLRenderer.getFogState();
        float end = fog.fogEnd * 1.5f, start = fog.fogStart / end;
        to.putFloat(160, 1 / end / (1 - start))
                .putFloat(164, -start / (1 - start))
                .putFloat(168, test)
                .putFloat(172, (reach + 1) * 8);
    }

    private static final String BLOCK = """
        layout(std140,binding=0) uniform Clouds {
            mat4 matrix,model;
            vec4 tint,offset;
            float fogScale,fogStart,alphaTest,extent;
        };
        """;
    private static final String VERTICES = """
        layout(std430,binding=12) readonly buffer Walls { uint words[]; };
        layout(location=0) out vec2 far;
        #ifdef LAYER
        layout(location=1) out vec2 uv;
        #else
        layout(location=1) flat out vec2 uv;
        #endif
        layout(location=2) flat out vec4 colour;
        const float E=9.765625E-4;
        void main() {
            uint i=uint(gl_VertexIndex)>>2u,k=uint(gl_VertexIndex)&3u;
            float a=float((k+1u)>>1u&1u),b=float(k>>1u);
            vec3 pos;
            float shade;
        #ifdef LAYER
            pos=vec3((2.0*a-1.0)*extent,gl_InstanceIndex==0?0.0:4.0-E,(2.0*b-1.0)*extent);
            shade=gl_InstanceIndex==0?178.0:255.0;
            uv=(pos.xz+offset.zw)/256.0;
        #else
            uint wall=words[uint(gl_InstanceIndex)-2u+i],side=wall>>20u;
            vec2 cell=vec2(ivec2(uvec2(wall,wall>>10u)&1023u)-512);
            uv=(cell+0.5+offset.zw)/256.0;
            float inner=(side&1u)==0u?0.0:1.0-E;
            pos=side<2u?vec3(cell.x+inner,4.0*b,cell.y+a):vec3(cell.x+a,4.0*b,cell.y+inner);
            shade=side<2u?229.0:204.0;
        #endif
            pos.xz-=offset.xy;
            colour=vec4(vec3(shade),204.0)/255.0*tint;
            far=(model*vec4(pos,1.0)).xz;
            gl_Position=matrix*vec4(pos,1.0);
        }
        """;
    private static final String PIXELS =
            """
            layout(push_constant) uniform Screen { CONSTANTS };
            layout(constant_id=0) const int btaMode=0;
            layout(binding=4) uniform sampler2D colortex;
            layout(location=0) in vec2 far;
            #ifdef LAYER
            layout(location=1) in vec2 uv;
            #else
            layout(location=1) flat in vec2 uv;
            #endif
            layout(location=2) flat in vec4 colour;
            layout(location=0) out vec4 FragColor;
            void main() {
                vec4 c=textureLod(colortex,uv,0.0);
            #ifdef LAYER
                if (c.a<alphaTest) discard;
            #endif
                c*=colour;
                c.a*=1.0-clamp(length(far)*fogScale+fogStart,0.0,1.0);
                if (btaMode!=0) {
                    vec4 g=vec4(clamp(c.rgb,0.0,1.0),btaMode==1?1.0:0.0);
                    c.rgb=vec3(dot(btaGrade[0],g),dot(btaGrade[1],g),dot(btaGrade[2],g));
                }
                FragColor=c;
                btaFinish();
            }
            """.replace("CONSTANTS", GammaCurve.CONSTANTS).replace("void main()", GammaCurve.CODE + "void main()");
}
