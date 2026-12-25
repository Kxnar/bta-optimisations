package btaoptimisations.mixin.texture;

import net.minecraft.client.holiday.Holidays;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.texturepack.TexturePack;
import net.minecraft.client.render.texturepack.TexturePackDefault;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Whether BTA's own textures include a file. BTA opens it to find out. */
@Mixin(value = TexturePackDefault.class, remap = false)
abstract class DefaultPackMixin {
    @Inject(method = "hasFile", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$hasFile(String file, CallbackInfoReturnable<Boolean> cir) {
        if (((Object) this).getClass() != TexturePackDefault.class || file == null) return;
        try {
            if (TexturePackDefault.class.getResource(file) != null) {
                cir.setReturnValue(true);
                return;
            }
            if (Boolean.TRUE.equals(GameSettings.ENABLE_HOLIDAY_TEXTURES.value)
                    && Holidays.getCurrentThemedHoliday() != null) {
                String holidayPath = ("/holidays/"
                                + Holidays.getCurrentThemedHoliday().getCustomResourcesSubPath() + "/" + file)
                        .replace("//", "/");
                if (TexturePack.class.getResource(holidayPath) != null) {
                    cir.setReturnValue(true);
                    return;
                }
            }
            cir.setReturnValue(false);
        } catch (Exception ignored) {
            // BTA's code runs into it as well, and handles it.
        }
    }
}
