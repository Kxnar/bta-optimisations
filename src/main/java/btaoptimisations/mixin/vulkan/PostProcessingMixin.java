package btaoptimisations.mixin.vulkan;

import btaoptimisations.vulkan.ColourGrade;
import btaoptimisations.vulkan.GammaCurve;
import btaoptimisations.vulkan.OpenGlOnVulkan;
import btaoptimisations.vulkan.PictureComparison;
import btaoptimisations.vulkan.RenderTargets;
import btaoptimisations.vulkan.ShaderProgram;
import btaoptimisations.vulkan.VulkanWindow;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.modelviewer.ScreenModelViewer;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.LightmapHelper;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.renderer.State;
import net.minecraft.client.render.shader.Shader;
import net.minecraft.client.render.shader.ShadersRenderer;
import net.minecraft.client.render.shader.framebuffer.FrameBuffer;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.enums.HumanArmorShape;
import net.minecraft.core.world.weather.Weathers;
import org.lwjgl.opengl.GL41;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Draws straight to the window when BTA's passes over the whole picture have nothing to do.
 *
 * <p>BTA draws the world into a framebuffer. A first pass takes it from there into a second framebuffer, with colour
 * correction and effects, and the interface is drawn on top. A last pass brings that to the window, with gamma and
 * colour blindness correction. With the usual settings, both only copy. Then draws to these framebuffers are
 * redirected to the window's image and the passes are left out.
 *
 * <p>With colours=fast that also happens when there is only colour correction and gamma. The shaders that draw the
 * world and the interface then do both, see {@link ColourGrade} and {@link GammaCurve}. BTA stores bytes after each
 * pass, so rounding only once can end up a step or two away from its colours.
 */
@Mixin(value = ShadersRenderer.class, remap = false)
abstract class PostProcessingMixin {
    @Shadow
    public Minecraft mc;

    @Shadow
    protected FrameBuffer worldFrameBuffer, gameFrameBuffer;
    @Shadow
    @Final
    protected Shader postShader, finalShader;
    @Shadow
    public int fbWidth, fbHeight, renderWidth, renderHeight;

    @Unique
    private static final boolean opt$fastColours = "fast".equals(System.getProperty("btaopt.colours"));

    /** Whether this frame leaves out the pass over the world, and the last one. Settings can change at any time. */
    @Unique
    private boolean opt$withoutWorldPass, opt$withoutLastPass;

    @Inject(
            method = "beginRenderGame",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/client/render/shader/ShadersRenderer;setupFramebuffer()V",
                            shift = At.Shift.AFTER),
            allow = 1)
    private void opt$beginGame(float partialTick, CallbackInfo ci) {
        opt$withoutLastPass = opt$canLeaveOutLastPass();
        // The framebuffer's depth stays in use, as the window has none of the right kind and size.
        if (opt$withoutLastPass) RenderTargets.redirectGame(gameFrameBuffer.getId());
    }

    @Inject(
            method = "beginRenderWorld",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/client/render/shader/ShadersRenderer;setupFramebuffer()V",
                            shift = At.Shift.AFTER),
            allow = 1)
    private void opt$beginWorld(float partialTick, CallbackInfo ci) {
        opt$withoutWorldPass = opt$canLeaveOutWorldPass();
        if (!opt$withoutWorldPass) return;
        RenderTargets.redirectWorld(worldFrameBuffer.getId(), gameFrameBuffer.getId());
        ColourGrade.begin(mc.ppm.lerped, opt$seesRed());
    }

    @Inject(method = "endRenderWorld", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$endWorld(float partialTick, CallbackInfo ci) {
        if (!opt$withoutWorldPass) return;
        ci.cancel();
        ColourGrade.end();
        RenderTargets.endWorld();
        gameFrameBuffer.bind();
        if (opt$withoutLastPass) {
            // Going on with the world's depth buffer saves a change of targets. The interface expects an empty one.
            RenderTargets.useDepthForGame(worldFrameBuffer.getId());
            GLRenderer.setDepthMask(true);
            OpenGlOnVulkan.clear(GL41.GL_DEPTH_BUFFER_BIT);
        }
        opt$leaveStateOfPass();
        LightmapHelper.instance.enableLightmapRendering();
    }

    @Inject(method = "endRenderGame", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$endGame(float partialTick, CallbackInfo ci) {
        GammaCurve.end();
        if (!opt$withoutLastPass) return;
        ci.cancel();
        RenderTargets.endGame();
        gameFrameBuffer.unbind();
        opt$leaveStateOfPass();
    }

    /** As it is after BTA has drawn a rectangle over the whole picture. */
    @Unique
    private void opt$leaveStateOfPass() {
        OpenGlOnVulkan.viewport(0, 0, fbWidth, fbHeight);
        GLRenderer.disableState(State.BLEND);
        GLRenderer.disableState(State.DEPTH_TEST);
        GLRenderer.disableState(State.CULL_FACE);
        GLRenderer.disableState(State.SCISSOR_TEST);
        OpenGlOnVulkan.useProgram(0);
    }

    @Unique
    private boolean opt$canLeaveOutLastPass() {
        if (!opt$isOrdinaryFrame() || !ShaderProgram.isLastPassOfBta(finalShader.id())) return false;
        if (mc.currentWorld == null || mc.skipRenderWorld || GameSettings.COLORBLINDNESS_FIX.value.ordinal() != 0)
            return false;
        // The setting's middle leaves colours as they are.
        if (GameSettings.GAMMA.value == .5f) return true;
        return opt$fastColours && GammaCurve.begin(GameSettings.GAMMA.value, opt$hasFewTranslucentFaces());
    }

    @Unique
    private boolean opt$canLeaveOutWorldPass() {
        if (!opt$isOrdinaryFrame() || !ShaderProgram.isWorldPassOfBta(postShader.id())) return false;
        if (renderWidth != fbWidth || renderHeight != fbHeight) return false;
        if (GameSettings.FXAA.value || GameSettings.BLOOM.value != 0) return false;
        if (mc.thePlayer == null || mc.currentScreen instanceof ScreenModelViewer) return false;
        if (GameSettings.HEAT_HAZE.value != 0) {
            float haze = mc.ppm.lerped.heatHaze;
            // The larger limit is less than a hundredth of a pixel.
            if (opt$fastColours ? haze >= .01f : haze > 0) return false;
        }
        return opt$fastColours || ColourGrade.changesNothing(mc.ppm.lerped, opt$seesRed());
    }

    /** Neither photo mode, nor scaled to the window, nor a frame that is to be drawn in BTA's way for comparison. */
    @Unique
    private boolean opt$isOrdinaryFrame() {
        return ((Object) this).getClass() == ShadersRenderer.class
                && VulkanWindow.hasSize(fbWidth, fbHeight)
                && !PictureComparison.withoutShortcuts();
    }

    /** Menus and rain draw many of them on top of each other. */
    @Unique
    private boolean opt$hasFewTranslucentFaces() {
        var weather = mc.currentWorld.getCurrentWeather();
        return mc.currentScreen == null && (weather == null || weather == Weathers.OVERWORLD_CLEAR);
    }

    @Unique
    private boolean opt$seesRed() {
        var helmet = mc.thePlayer.getItemInArmorSlot(HumanArmorShape.HEAD);
        return helmet != null && helmet.itemID == Blocks.PUMPKIN_REDSTONE.id();
    }
}
