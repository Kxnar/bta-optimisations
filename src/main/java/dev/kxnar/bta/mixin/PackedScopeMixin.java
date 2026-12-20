package dev.kxnar.bta.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.mesh.PackedUpload;
import net.minecraft.client.render.terrain.ChunkRendererMultiDraw;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(value=ChunkRendererMultiDraw.class,remap=false)
abstract class PackedScopeMixin {
    @WrapMethod(method="rebuild")
    private boolean opt$transfer(boolean priority,Operation<Boolean> original) {
        PackedUpload.enter();
        try { return original.call(priority); }
        finally { PackedUpload.leave(); }
    }
}
