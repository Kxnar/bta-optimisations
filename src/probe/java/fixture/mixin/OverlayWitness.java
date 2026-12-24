package fixture.mixin;

import fixture.PopulationShadow;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.ChunkSectionTilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = ChunkSection.class, remap = false)
abstract class OverlayWitness {
    @Inject(method = "setBlockId", at = @At("HEAD"), allow = 1)
    private void place(ChunkSectionTilePosc p, int id, CallbackInfo ci) {
        PopulationShadow.write((ChunkSection) (Object) this, p, id, false);
    }

    @Inject(method = "setData(Lnet/minecraft/core/world/pos/ChunkSectionTilePosc;I)V", at = @At("HEAD"), allow = 1)
    private void change(ChunkSectionTilePosc p, int data, CallbackInfo ci) {
        PopulationShadow.write((ChunkSection) (Object) this, p, data, true);
    }

    @Inject(method = "getBlockId", at = @At("RETURN"), require = 2, allow = 2)
    private void block(ChunkSectionTilePosc p, CallbackInfoReturnable<Integer> cir) {
        PopulationShadow.read((ChunkSection) (Object) this, p, cir.getReturnValueI(), false);
    }

    @Inject(
            method = "getData(Lnet/minecraft/core/world/pos/ChunkSectionTilePosc;)I",
            at = @At("RETURN"),
            require = 2,
            allow = 2)
    private void data(ChunkSectionTilePosc p, CallbackInfoReturnable<Integer> cir) {
        PopulationShadow.read((ChunkSection) (Object) this, p, cir.getReturnValueI(), true);
    }
}
