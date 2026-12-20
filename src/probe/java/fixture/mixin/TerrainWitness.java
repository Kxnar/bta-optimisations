package fixture.mixin;

import fixture.TerrainTimers;
import net.minecraft.client.render.terrain.TerrainRendererMultiDraw;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=TerrainRendererMultiDraw.class,remap=false)
abstract class TerrainWitness {
    @Inject(method="renderSolidTerrain",at=@At("HEAD"))
    private void solid(float partial,CallbackInfo ci) { TerrainTimers.begin(true); }

    @Inject(method="renderTranslucentTerrain",at=@At("HEAD"))
    private void translucent(float partial,CallbackInfo ci) { TerrainTimers.begin(false); }

    @Inject(method={"renderSolidTerrain","renderTranslucentTerrain"},at=@At("RETURN"),require=2)
    private void complete(float partial,CallbackInfo ci) { TerrainTimers.end(); }
}
