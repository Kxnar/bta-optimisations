package btaoptimisations.mixin.vulkan;

import btaoptimisations.vulkan.FrameSubmitter;
import btaoptimisations.vulkan.VulkanWindow;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Screen;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.world.WorldClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hands a finished frame to {@link FrameSubmitter} as soon as nothing more is drawn to it, which is after BTA has
 * looked for its screenshot key. Otherwise it waits until BTA updates the window at the start of the next frame.
 * With a frame limit, a menu or a loading screen that is early enough.
 */
@Mixin(value = Minecraft.class, remap = false)
abstract class FrameSubmitMixin {
    @Shadow
    public WorldClient currentWorld;

    @Shadow
    public Screen currentScreen;

    @Shadow
    public boolean skipRenderWorld;

    @Inject(
            method = "run",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/client/Minecraft;screenshotListener()V",
                            shift = At.Shift.AFTER),
            allow = 1)
    private void opt$submit(CallbackInfo ci) {
        boolean limited = GameSettings.ENABLE_VSYNC.value || GameSettings.CUSTOM_FPS_LIMIT.value != 0;
        if (currentWorld == null || currentScreen != null || skipRenderWorld || limited) return;
        if (FrameSubmitter.isUseful((Minecraft) (Object) this)) VulkanWindow.presentEarly();
    }
}
