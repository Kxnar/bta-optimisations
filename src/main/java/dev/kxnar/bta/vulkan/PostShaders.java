package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.OpenGlState.*;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_fragment_shader;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_vertex_shader;

import dev.kxnar.bta.texture.ShaderSources;
import org.lwjgl.system.MemoryStack;

/**
 * Specialised versions of BTA's post-processing shaders ({@code post/post} and {@code post/base}).
 *
 * <p>When heat haze, FXAA and bloom are inactive, BTA's world post-pass still declares {@code depthtex0} (forcing a
 * depth buffer decompression every frame) and carries large unused branches. Likewise, the final pass declares an
 * unused {@code depthtex0} and runs {@code pow(c, 0.5)} instead of {@code sqrt(c)} at maximum gamma. Replacing them
 * with a fullscreen triangle and {@code texelFetch} preserves exact results while avoiding unnecessary memory traffic.
 */
final class PostShaders {
    private PostShaders() {}

    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.post");

    // Digests of BTA's fullscreen vertex shaders, both raw and after ShaderSources.fullscreen.
    private static final String POST_VERT_RAW = "9c0398a3564d878f525a223b3015ea0da4890e17d04d2e7bc79dcb631fc31e72",
            POST_VERT_MOD = "a2f1a204e5c8ef5794837f1ec3dda53e9a7d2d1b20b79177d3c37b7eef5bf0d8",
            FINAL_VERT_RAW = "abcb4c505aaefd14c93c119461a1e4cbe08820832365daf4d0a30d79bbd02259",
            FINAL_VERT_MOD = "70e6fab106435ce6080e95b79280083932f539f65e12c1a79f14a05e003bcd95";
    private static final int WORLD_UNIFORM_BYTES = 32, FINAL_UNIFORM_BYTES = 16;

    /** What {@link DrawCalls} needs to run a specialized post pass instead of BTA's shader. */
    sealed interface Replacement {
        ShaderProgram program();
    }

    record World(
            ShaderProgram program,
            int brightness,
            int contrast,
            int exposure,
            int saturation,
            int rMod,
            int gMod,
            int bMod,
            int fxaa,
            int heatHaze,
            int bloom,
            int shaderEffect)
            implements Replacement {}

    record Final(ShaderProgram program, int gamma, int cbCorrectionMode) implements Replacement {}

    /** Our replacement for BTA's world or final post-processing program, or null if not recognized. */
    static Replacement replacementFor(MemoryStack stack, ShaderProgram original) {
        if (OFF || original.stages.size() != 2) return null;
        if (original.uniformLocations.getOrDefault("colortex0", -1) != ShaderProgram.FIRST_TEXTURE) return null;
        String vertexDigest = null;
        for (var stage : original.stages) {
            if (stage.index() == ShaderProgram.VERTEX) vertexDigest = ShaderSources.digest(stage.source);
        }
        if (vertexDigest == null) return null;
        if (original.isWorldPass() && (vertexDigest.equals(POST_VERT_RAW) || vertexDigest.equals(POST_VERT_MOD))) {
            return worldReplacement(stack, original);
        }
        if (original.isLastPass() && (vertexDigest.equals(FINAL_VERT_RAW) || vertexDigest.equals(FINAL_VERT_MOD))) {
            return finalReplacement(stack, original);
        }
        return null;
    }

    private static World worldReplacement(MemoryStack stack, ShaderProgram original) {
        int brightness = location(original, "brightness");
        int contrast = location(original, "contrast");
        int exposure = location(original, "exposure");
        int saturation = location(original, "saturation");
        int rMod = location(original, "rMod");
        int gMod = location(original, "gMod");
        int bMod = location(original, "bMod");
        int fxaa = location(original, "fxaa");
        int heatHaze = location(original, "heatHaze");
        int bloom = location(original, "bloom");
        int shaderEffect = location(original, "shaderEffect");
        if (brightness < 0
                || contrast < 0
                || exposure < 0
                || saturation < 0
                || rMod < 0
                || gMod < 0
                || bMod < 0
                || fxaa < 0
                || heatHaze < 0
                || bloom < 0
                || shaderEffect < 0) return null;
        var ours = compile(stack, original, "post_world", WORLD_UNIFORM_BYTES);
        return new World(
                ours,
                brightness,
                contrast,
                exposure,
                saturation,
                rMod,
                gMod,
                bMod,
                fxaa,
                heatHaze,
                bloom,
                shaderEffect);
    }

    private static Final finalReplacement(MemoryStack stack, ShaderProgram original) {
        int gamma = location(original, "gamma");
        int cbMode = location(original, "cbCorrectionMode");
        if (gamma < 0 || cbMode < 0) return null;
        var ours = compile(stack, original, "post_final", FINAL_UNIFORM_BYTES);
        return new Final(ours, gamma, cbMode);
    }

    private static int location(ShaderProgram program, String name) {
        int loc = program.uniformLocations.getOrDefault(name, -1);
        return loc >= ShaderProgram.FIRST_TEXTURE ? -1 : loc;
    }

    private static ShaderProgram compile(MemoryStack stack, ShaderProgram original, String name, int uniformBytes) {
        var ours = new ShaderProgram(original.textureUnits);
        ours.name = name;
        ours.uniformBytes = uniformBytes;
        ours.textureCount = 1;
        String vertexSource = ShaderFiles.read("fullscreen.vert");
        String fragmentSource = ShaderFiles.read(name + ".frag");
        ours.packetModule = ShaderCache.module(stack, vertexSource, shaderc_vertex_shader, name);
        ours.modules[ShaderProgram.FRAGMENT] = ShaderCache.module(stack, fragmentSource, shaderc_fragment_shader, name);
        ours.identity = ShaderProgram.hash(vertexSource + fragmentSource);
        return ours;
    }

    /**
     * Checks whether a draw matches BTA's fullscreen post-processing quad and prepares the specialized shader.
     * @return the specialized {@link Prepared} draw, or null to fall back to BTA's original shader
     */
    static Prepared prepare(
            ShaderProgram original, RenderTarget target, int mode, int first, int vertices, int instances) {
        var replacement = original.postReplacement;
        if (replacement == null || PictureComparison.withoutShortcuts()) return null;
        if (mode != GL_TRIANGLE_STRIP || first != 0 || vertices != 4 || instances != 1) return null;
        if (blending || usesLogicOperation() || depthTest || scissorTest || colorMask != PipelineState.ALL_CHANNELS) {
            return null;
        }
        if (target.color == null || RenderTargets.isGraded(target) || GammaCurve.appliesTo(target)) return null;
        if (viewport[0] != 0
                || viewport[1] != 0
                || viewport[2] != target.color.width
                || viewport[3] != target.color.height) return null;

        var source = textureOfUnit(original.textureUnits[0]);
        if (source == null || source.id == 0 || source == target.color || source == target.depth) return null;
        boolean exactPixel = !source.isOfWindow
                && source.levels == 1
                && source.width == target.color.width
                && source.height == target.color.height;
        if (!exactPixel) return null;
        int features = 0;

        if (replacement instanceof World world) {
            var in = original.uniforms;
            if (in.getFloat(world.heatHaze) > 0 || in.getInt(world.fxaa) != 0 || in.getInt(world.bloom) > 0) {
                return null;
            }
            if (in.getInt(world.shaderEffect) == 1) features |= ShaderFeatures.RED_EFFECT;
            var out = world.program.uniforms;
            out.putFloat(0, in.getFloat(world.brightness));
            out.putFloat(4, in.getFloat(world.contrast));
            out.putFloat(8, in.getFloat(world.exposure));
            out.putFloat(12, in.getFloat(world.saturation));
            out.putFloat(16, in.getFloat(world.rMod));
            out.putFloat(20, in.getFloat(world.gMod));
            out.putFloat(24, in.getFloat(world.bMod));
            out.putFloat(28, 0);
            world.program.uniformsChanged = true;
            return new Prepared(world.program, features, RenderPasses.DISCARD_COLOR, false);
        }
        if (replacement instanceof Final last) {
            var in = original.uniforms;
            int cbMode = in.getInt(last.cbCorrectionMode);
            if (cbMode >= 1 && cbMode <= 4) return null;
            float exponent = 1.0f - in.getFloat(last.gamma) + 0.5f;
            if (exponent == 0.5f) features |= ShaderFeatures.SQRT_GAMMA;
            var out = last.program.uniforms;
            out.putFloat(0, exponent);
            out.putFloat(4, 0);
            out.putFloat(8, 0);
            out.putFloat(12, 0);
            last.program.uniformsChanged = true;
            boolean omitDepth = target.isWindow();
            int clear = RenderPasses.DISCARD_COLOR | (omitDepth ? RenderPasses.NO_DEPTH : 0);
            return new Prepared(last.program, features, clear, omitDepth);
        }
        return null;
    }

    /** Ready-to-draw state for a specialized fullscreen post-processing pass. */
    record Prepared(ShaderProgram program, int features, int passFlags, boolean omitDepth) {}
}
