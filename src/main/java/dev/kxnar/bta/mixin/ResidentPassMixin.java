package dev.kxnar.bta.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.mesh.LiveTerrain;
import net.minecraft.client.render.terrain.TerrainRendererMultiDraw;
import org.spongepowered.asm.mixin.Mixin;

/** Covers both invocations of the translucent list, including its depth-only pass. */
@Mixin(value=TerrainRendererMultiDraw.class,remap=false)
abstract class ResidentPassMixin {
    @WrapMethod(method={"renderSolidTerrain","renderTranslucentTerrain"})
    private void opt$pass(float partialTicks,Operation<Void> original) {
        LiveTerrain.begin();
        try { original.call(partialTicks); }
        finally { LiveTerrain.end(); }
    }
}
