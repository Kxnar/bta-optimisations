package bench.mixin;

import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.ChunkTilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value = Chunk.class, remap = false)
abstract class Column {
    @Inject(method = "setBlockIdData(Lnet/minecraft/core/world/pos/ChunkTilePosc;IIZ)Z", at = @At("HEAD"))
    private void bench$write(ChunkTilePosc p, int id, int data, boolean raw, CallbackInfoReturnable<Boolean> cir) {
        bench.Reopen.write((Chunk) (Object) this, p.x(), p.y(), p.z(), id, data);
    }

    @Inject(method = "setBlockData(Lnet/minecraft/core/world/pos/ChunkTilePosc;I)Z", at = @At("HEAD"))
    private void bench$data(ChunkTilePosc p, int data, CallbackInfoReturnable<Boolean> cir) {
        bench.Reopen.write((Chunk) (Object) this, p.x(), p.y(), p.z(), -1, data);
    }

    @Inject(method = "onLoad", at = @At("HEAD"))
    private void bench$enter(CallbackInfo ci) {
        bench.Reopen.entered((Chunk) (Object) this);
    }
}
