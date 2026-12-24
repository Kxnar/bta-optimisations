package dev.kxnar.bta.mixin.vulkan;

import dev.kxnar.bta.mesh.VisibleSections;
import dev.kxnar.bta.vulkan.HudTextCache;
import dev.kxnar.bta.vulkan.TerrainRenderer;
import dev.kxnar.bta.vulkan.ToastTextCache;
import net.minecraft.client.gui.hud.HudIngame;
import net.minecraft.client.gui.hud.component.HudComponentInfoOverlay;
import net.minecraft.client.gui.toasts.GuiElementToastsHud;
import net.minecraft.client.render.font.FontRenderer;
import net.minecraft.client.render.renderer.BlendFactor;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.renderer.State;
import net.minecraft.core.util.helper.MathHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = HudIngame.class, remap = false)
abstract class DebugHudMixin {
    @Shadow
    public float prevVignetteBrightness;

    // The texture darkens by at most this much, which has to reach half a step
    // of an 8-bit channel to change the image.
    @Inject(method = "renderVignette", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$invisible(float light, int w, int h, CallbackInfo ci) {
        float next = prevVignetteBrightness + (MathHelper.clamp(1 - light, 0f, 1f) - prevVignetteBrightness) * .01f;
        if (next >= .5f / 255) return;
        prevVignetteBrightness = next;
        GLRenderer.setDepthMask(true);
        GLRenderer.enableState(State.DEPTH_TEST);
        GLRenderer.setColor4f(1, 1, 1, 1);
        GLRenderer.setBlendFunc(BlendFactor.SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA);
        ci.cancel();
    }

    // The debug screen counts BTA's own terrain lists, which are empty.
    @ModifyConstant(method = "renderGameOverlay", constant = @Constant(stringValue = "OpenGL "), require = 0)
    private String opt$api(String name) {
        return "Vulkan 1.3 as OpenGL ";
    }

    @ModifyArg(
            method = "renderGameOverlay",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Ljava/lang/StringBuilder;append(I)Ljava/lang/StringBuilder;",
                            ordinal = 0),
            slice = @Slice(from = @At(value = "CONSTANT", args = "stringValue= T: ")),
            require = 0)
    private int opt$visible(int none) {
        return TerrainRenderer.shown(0) + TerrainRenderer.shown(1);
    }

    @ModifyArg(
            method = "renderGameOverlay",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Ljava/lang/StringBuilder;append(I)Ljava/lang/StringBuilder;",
                            ordinal = 1),
            slice = @Slice(from = @At(value = "CONSTANT", args = "stringValue= T: ")),
            require = 0)
    private int opt$total(int none) {
        return VisibleSections.MAIN.stored();
    }

    @ModifyArg(
            method = "renderGameOverlay",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Ljava/lang/StringBuilder;append(I)Ljava/lang/StringBuilder;",
                            ordinal = 2),
            slice = @Slice(from = @At(value = "CONSTANT", args = "stringValue= T: ")),
            require = 0)
    private int opt$packets(int none) {
        return VisibleSections.MAIN.stored();
    }

    @Mixin(value = HudComponentInfoOverlay.class, remap = false)
    abstract static class Info {
        @Shadow
        protected StringBuilder[] lines;

        @Shadow
        protected int[] colors;

        @Shadow
        protected int lineIndex;

        @Shadow
        private void drawLines(int x, int y) {
            throw new AssertionError();
        }

        @Unique
        private final HudTextCache opt$info = new HudTextCache();

        // The pinned component only fills string builders between start and
        // drawLines. Defer opening the font tessellator until an actual miss.
        @Redirect(
                method = "render",
                at =
                        @At(
                                value = "INVOKE",
                                target = "Lnet/minecraft/client/render/font/FontRenderer;startDrawingDeferred()V"),
                allow = 1)
        private void opt$defer(FontRenderer font) {
            opt$info.start(font);
        }

        @Redirect(
                method = "render",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/client/gui/hud/component/HudComponentInfoOverlay;drawLines(II)V"),
                allow = 1)
        private void opt$lines(HudComponentInfoOverlay info, int x, int y) {
            if (opt$info.prepare(lines, colors, lineIndex, x, y, info.getBaseXSize(), info.getBaseYSize()))
                drawLines(x, y);
        }

        @Redirect(
                method = "render",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/font/FontRenderer;draw(D)V"),
                allow = 1)
        private void opt$finish(FontRenderer font, double z) {
            opt$info.render(font, z);
        }
    }

    @Mixin(value = GuiElementToastsHud.class, remap = false)
    abstract static class Toasts {
        @Unique
        private final ToastTextCache opt$toast = new ToastTextCache();

        @Redirect(
                method = "renderToast",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/client/gui/toasts/GuiElementToastsHud;drawStringConstrained(Lnet/minecraft/client/render/font/FontRenderer;Ljava/lang/CharSequence;IIII)V"),
                allow = 1)
        private void opt$constrained(
                GuiElementToastsHud self, FontRenderer font, CharSequence chars, int x, int y, int maxWidth, int argb) {
            if (self.zLevel != 0f || !opt$toast.draw(font, chars, x, y, maxWidth, argb, true))
                self.drawStringConstrained(font, chars, x, y, maxWidth, argb);
        }

        @Redirect(
                method = "renderToast",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/client/gui/toasts/GuiElementToastsHud;drawStringNoShadow(Lnet/minecraft/client/render/font/FontRenderer;Ljava/lang/CharSequence;III)V"),
                require = 2,
                allow = 2)
        private void opt$plain(
                GuiElementToastsHud self, FontRenderer font, CharSequence chars, int x, int y, int argb) {
            if (self.zLevel != 0f || !opt$toast.draw(font, chars, x, y, 0, argb, false))
                self.drawStringNoShadow(font, chars, x, y, argb);
        }
    }
}
