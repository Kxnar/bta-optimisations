package btaoptimisations.mixin.vulkan;

import net.minecraft.client.gui.hud.HudIngame;
import net.minecraft.client.render.renderer.BlendFactor;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.renderer.State;
import net.minecraft.core.util.helper.MathHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Leaves out the dark edges of the screen while nobody can see them. BTA blends a picture over the whole screen, whose
 * strength slowly follows the light around the player. In daylight that is too little to change any pixel.
 */
@Mixin(value = HudIngame.class, remap = false)
abstract class VignetteMixin {
    @Shadow
    public float prevVignetteBrightness;

    /** Half a step of a colour channel. Less than that is rounded away. */
    @Unique
    private static final float opt$LEAST_VISIBLE = .5f / 255;

    @Inject(method = "renderVignette", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$skipInvisible(float light, int width, int height, CallbackInfo ci) {
        // As BTA computes it.
        float target = MathHelper.clamp(1 - light, 0f, 1f);
        float next = prevVignetteBrightness + (target - prevVignetteBrightness) * .01f;
        if (next >= opt$LEAST_VISIBLE) return;
        ci.cancel();
        prevVignetteBrightness = next;
        // What BTA leaves behind.
        GLRenderer.setDepthMask(true);
        GLRenderer.enableState(State.DEPTH_TEST);
        GLRenderer.setColor4f(1, 1, 1, 1);
        GLRenderer.setBlendFunc(BlendFactor.SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA);
    }
}
