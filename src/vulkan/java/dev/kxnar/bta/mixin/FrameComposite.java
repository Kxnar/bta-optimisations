package dev.kxnar.bta.mixin;

import static net.minecraft.client.render.shader.framebuffer.FrameBuffer.AttachmentType.*;

import dev.kxnar.bta.vk.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.modelviewer.ScreenModelViewer;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.LightmapHelper;
import net.minecraft.client.render.renderer.*;
import net.minecraft.client.render.shader.*;
import net.minecraft.client.render.shader.Shader;
import net.minecraft.client.render.shader.framebuffer.FrameBuffer;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.enums.HumanArmorShape;
import net.minecraft.core.world.weather.Weathers;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Frame targets are still owned by the live pack. Resolve the current
 * attachments every pass, including after resize, MSAA and shader reload. */
@Mixin(value = ShadersRenderer.class, remap = false)
abstract class FrameComposite {
    @Shadow
    public Minecraft mc;

    @Shadow
    protected FrameBuffer worldFrameBuffer, gameFrameBuffer;
    @Shadow
    @Final
    protected Shader postShader, finalShader;
    @Shadow
    public int fbWidth, fbHeight, renderWidth, renderHeight;

    @Shadow
    public abstract void setupFramebuffer();

    @Unique
    private boolean opt$supported() {
        var type = ((Object) this).getClass();
        return type == ShadersRenderer.class || type == PhotoModeRenderer.class;
    }

    // For comparison with BTA's own passes.
    @Unique
    private static final boolean opt$pairs = Boolean.getBoolean("btaopt.audit") || Boolean.getBoolean("btaopt.pairs");

    @Unique
    private static boolean opt$passes() {
        return opt$pairs && Boolean.getBoolean("btaopt.passes");
    }

    // BTA stores bytes after the world, after its colour correction and after
    // gamma. Doing all three in the shaders that draw saves passes, but rounds
    // less often and so ends up a step or two away from its colours.
    @Unique
    private static final boolean opt$merges = "fast".equals(System.getProperty("btaopt.colours"));

    @Unique
    private static boolean opt$merged() {
        return opt$merges != FrameStats.other("colours");
    }

    // Without gamma or colour blindness correction BTA's last pass copies the
    // game's image to the window. Draw to the window in the first place then.
    // Curve does the same with gamma.
    // Settings can change at any time, so this holds for one whole frame.
    @Unique
    private boolean opt$last;

    @Unique
    private void opt$destination() {
        if (opt$last) {
            gameFrameBuffer.bind();
            // The window has no depth buffer of the right kind and size of its own.
            Commands.redirectGame(gameFrameBuffer.getId());
        } else if (finalShader.isEnabled()) gameFrameBuffer.bind();
        else gameFrameBuffer.unbind();
    }

    @Inject(method = "beginRenderGame", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$game(float t, CallbackInfo ci) {
        if (!opt$supported()) return;
        ci.cancel();
        setupFramebuffer();
        opt$last = !opt$passes()
                && Commands.window(fbWidth, fbHeight)
                && mc.currentWorld != null
                && !mc.skipRenderWorld
                && ((Object) this).getClass() == ShadersRenderer.class
                && Commands.copies(finalShader.id())
                && GameSettings.COLORBLINDNESS_FIX.value.ordinal() == 0
                && (GameSettings.GAMMA.value == .5f
                        || opt$merged() && Curve.begin(GameSettings.GAMMA.value, opt$simple()));
        opt$destination();
        Commands.useProgram(0);
        Commands.viewport(0, 0, fbWidth, fbHeight);
    }

    // Menus and rain draw many translucent faces on top of each other.
    @Unique
    private boolean opt$simple() {
        var weather = mc.currentWorld.getCurrentWeather();
        return mc.currentScreen == null && (weather == null || weather == Weathers.OVERWORLD_CLEAR);
    }

    @Inject(method = "beginRenderWorld", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$world(float t, CallbackInfo ci) {
        if (!opt$supported()) return;
        ci.cancel();
        setupFramebuffer();
        worldFrameBuffer.bind();
        opt$corrected = opt$correct();
        if (opt$corrected) {
            Commands.redirectWorld(worldFrameBuffer.getId(), gameFrameBuffer.getId());
            Grade.begin(mc.ppm.lerped, opt$red());
        }
        Commands.viewport(0, 0, renderWidth, renderHeight);
        Commands.useProgram(0);
    }

    @Unique
    private boolean opt$corrected;

    @Unique
    private boolean opt$red() {
        var helmet = mc.thePlayer.getItemInArmorSlot(HumanArmorShape.HEAD);
        return helmet != null && helmet.itemID == Blocks.PUMPKIN_REDSTONE.id();
    }

    // The world's own pass only corrects colours unless one of these effects is on.
    @Unique
    private boolean opt$correct() {
        return !opt$passes()
                && ((Object) this).getClass() == ShadersRenderer.class
                && Commands.window(renderWidth, renderHeight)
                && renderWidth == fbWidth
                && renderHeight == fbHeight
                && Commands.corrects(postShader.id())
                && !GameSettings.FXAA.value
                && GameSettings.BLOOM.value == 0
                && mc.thePlayer != null
                && !(mc.currentScreen instanceof ScreenModelViewer)
                // Less than a hundredth of a pixel, or nothing at all.
                && (GameSettings.HEAT_HAZE.value == 0
                        || mc.ppm.lerped.heatHaze < (opt$merged() ? .01f : Float.MIN_VALUE))
                && (opt$merged() || Grade.nothing(mc.ppm.lerped, opt$red()));
    }

    @Unique
    private void opt$resolve(FrameBuffer input, Shader shader, float t, boolean world) {
        input.blit();
        var output = input.getOutputBuffer();
        if (shader.isEnabled()) {
            shader.bind();
            Commands.activeTexture(33984);
            output.getAttachment(COLOR).bindForOutput();
            shader.uniformInt("colortex0", 0);
            if (world) {
                Commands.activeTexture(33985);
                output.getAttachment(DEPTH).bindForOutput();
                shader.uniformInt("depthtex0", 1);
                Commands.activeTexture(33984);
                mc.ppm.enabled = true;
            }
            try {
                ShaderHelper.setUniforms(mc, shader, t);
            } finally {
                if (world) mc.ppm.enabled = false;
            }
        } else {
            Commands.useProgram(0);
            output.getAttachment(COLOR).bindForOutput();
        }
        if (world) opt$destination();
        Commands.viewport(0, 0, fbWidth, fbHeight);
        ShaderHelper.drawFullscreenRect();
        if (world) LightmapHelper.instance.enableLightmapRendering();
        Commands.useProgram(0);
    }

    // What drawing a fullscreen rectangle leaves behind.
    @Unique
    private static void opt$plain() {
        GLRenderer.disableState(State.BLEND);
        GLRenderer.disableState(State.DEPTH_TEST);
        GLRenderer.disableState(State.CULL_FACE);
        GLRenderer.disableState(State.SCISSOR_TEST);
    }

    @Inject(method = "endRenderWorld", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$post(float t, CallbackInfo ci) {
        if (!opt$supported()) return;
        ci.cancel();
        if (opt$corrected) {
            Grade.end();
            Commands.redirectWorld(-1, 0);
            opt$destination();
            if (opt$last) {
                // Both are as large as the window. The interface expects an empty one.
                Commands.shareDepth(worldFrameBuffer.getId());
                GLRenderer.setDepthMask(true);
                Commands.clear(256);
            }
            Commands.viewport(0, 0, fbWidth, fbHeight);
            opt$plain();
            LightmapHelper.instance.enableLightmapRendering();
            Commands.useProgram(0);
        } else opt$resolve(worldFrameBuffer, postShader, t, true);
        GameFrame.composites++;
    }

    @Inject(method = "endRenderGame", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$final(float t, CallbackInfo ci) {
        if (!opt$supported()) return;
        ci.cancel();
        Curve.end();
        if (opt$last) {
            Commands.redirectGame(-1);
            gameFrameBuffer.unbind();
            Commands.viewport(0, 0, fbWidth, fbHeight);
            opt$plain();
            Commands.useProgram(0);
        } else opt$resolve(gameFrameBuffer, finalShader, t, false);
        GameFrame.finals++;
    }
}
