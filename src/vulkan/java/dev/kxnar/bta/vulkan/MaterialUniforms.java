package dev.kxnar.bta.vulkan;

import java.nio.FloatBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.shader.ShaderHelper;
import net.minecraft.core.util.helper.Color;
import org.joml.Matrix4fc;
import org.joml.Vector4fc;

/** A layout belongs to exactly one linked material. Nothing survives relink.
 * Look up names at link time and serialize only fields the shader declares. */
public final class MaterialUniforms {
    private final ShaderProgram program;
    private final int model, texture, normal, strength, alpha, color, angle, tick, partial, time, line, viewport;
    private final int ambient, pos1, pos2, diffuse1, diffuse2;
    private final FloatBuffer data;
    private final float[] values = new float[16];
    private static long sunFrame = -1, sunTime;
    private static Object sunWorld;
    private static float sunPt, sunValue;
    static long writes;

    MaterialUniforms(ShaderProgram p) {
        program = p;
        data = p.data.asFloatBuffer();
        model = offset("model");
        texture = offset("texture");
        normal = offset("normalTransform");
        strength = offset("uLightMapStrength");
        alpha = offset("uAlphaTest");
        color = offset("uColor");
        angle = offset("uCelestialAngle");
        tick = offset("uCurrentTick");
        partial = offset("uPartialTick");
        time = offset("frameTimeCounter");
        line = offset("uLineWidth");
        viewport = offset("uViewPortSize");
        ambient = offset("lightModelAmbient");
        pos1 = offset("lightSourcePosition1");
        pos2 = offset("lightSourcePosition2");
        diffuse1 = offset("lightSourceDiffuse1");
        diffuse2 = offset("lightSourceDiffuse2");
    }

    private int offset(String name) {
        int n = program.locations.getOrDefault(name, -1);
        return n < 0 || n >= program.bytes ? -1 : n >> 2;
    }

    private void matrix(int slot, Matrix4fc m) {
        if (slot >= 0) data.put(slot, m.get(values), 0, 16);
    }

    private void vector(int slot, Vector4fc v) {
        if (slot >= 0)
            data.put(slot, v.x()).put(slot + 1, v.y()).put(slot + 2, v.z()).put(slot + 3, v.w());
    }

    private void fill(int slot, float value) {
        if (slot >= 0)
            data.put(slot, value).put(slot + 1, value).put(slot + 2, value).put(slot + 3, value);
    }

    public static MaterialUniforms get(int program) {
        ShaderProgram p = OpenGlOnVulkan.programs.get(program);
        return p == null ? null : p.material;
    }

    public void upload() {
        populate(Minecraft.getMinecraft());
        writes++;
    }

    private void populate(Minecraft minecraft) {
        program.dirty = true;
        matrix(model, GLRenderer.modelM4f());
        matrix(texture, GLRenderer.textureM4f());
        if (strength >= 0) data.put(strength, GLRenderer.getLightMapStrength());
        if (alpha >= 0) data.put(alpha, GLRenderer.getAlphaTest());
        if (color >= 0) {
            int rgb = GLRenderer.getColor();
            data.put(color, Color.redFromInt(rgb) / 255f)
                    .put(color + 1, Color.greenFromInt(rgb) / 255f)
                    .put(color + 2, Color.blueFromInt(rgb) / 255f)
                    .put(color + 3, Color.alphaFromInt(rgb) / 255f);
        }
        float pt = minecraft.timer.partialTicks;
        if (angle >= 0) {
            var world = minecraft.currentWorld;
            float sun = 0;
            // Do not keep a world that has been left.
            if (world == null) sunWorld = null;
            else {
                long f = VulkanDevice.gpu.sent, wt = world.getWorldTime();
                if (f == sunFrame && world == sunWorld && wt == sunTime && pt == sunPt) sun = sunValue;
                else {
                    sun = sunValue = world.getCelestialAngle(pt);
                    sunFrame = f;
                    sunWorld = world;
                    sunTime = wt;
                    sunPt = pt;
                }
            }
            data.put(angle, sun);
        }
        if (tick >= 0) data.put(tick, minecraft.ticksRan + pt);
        if (partial >= 0) data.put(partial, pt);
        if (time >= 0) data.put(time, ShaderHelper.getFrameTimeCounter());
        if (line >= 0) data.put(line, GLRenderer.getLineWidth());
        if (viewport >= 0) {
            double scale = (float) GameSettings.RENDER_SCALE.value.scale;
            data.put(viewport, (int) (scale * minecraft.gameWindow.getWidthPixels()));
            data.put(viewport + 1, (int) (scale * minecraft.gameWindow.getHeightPixels()));
        }
        matrix(normal, GLRenderer.globalGetNormalTransformMatrix());
        var a = GLRenderer.globalGetLight0();
        var b = GLRenderer.globalGetLight1();
        vector(pos1, a.position);
        vector(pos2, b.position);
        if (GLRenderer.globalGetLightEnabled()) {
            vector(ambient, GLRenderer.globalGetLightModelAmbient());
            vector(diffuse1, a.diffuse);
            vector(diffuse2, b.diffuse);
        } else {
            fill(ambient, 1);
            fill(diffuse1, 0);
            fill(diffuse2, 0);
        }
    }
}
