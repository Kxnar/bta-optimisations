package dev.kxnar.bta.mixin;

import dev.kxnar.bta.mesh.SectionJob;
import net.minecraft.client.render.texture.stitcher.IconCoordinate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=IconCoordinate.class, remap=false)
abstract class UvMixin {
    @Inject(method="cacheUVs", at=@At("HEAD"), allow=1)
    private void opt$layoutChanged(CallbackInfo ci) { SectionJob.invalidate(); }
}
