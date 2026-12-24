package fixture.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import fixture.TerrainTimers;
import net.minecraft.client.render.terrain.TerrainRendererMultiDraw;
import org.spongepowered.asm.mixin.Mixin;

/** Wrap the entire dispatch so both a displaced and an original pass end the query. */
@Mixin(value = TerrainRendererMultiDraw.class, remap = false)
abstract class TerrainWitness {
    @WrapMethod(method = "renderSolidTerrain")
    private void solid(float partial, Operation<Void> pass) {
        TerrainTimers.begin(true);
        try {
            pass.call(partial);
        } finally {
            TerrainTimers.end();
        }
    }

    @WrapMethod(method = "renderTranslucentTerrain")
    private void translucent(float partial, Operation<Void> pass) {
        TerrainTimers.begin(false);
        try {
            pass.call(partial);
        } finally {
            TerrainTimers.end();
        }
    }
}
