package bench.mixin;

import bench.Reopen;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.ChunkTilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = Chunk.class, remap = false)
abstract class Column {
    @Inject(method = "setBlockIdData(Lnet/minecraft/core/world/pos/ChunkTilePosc;IIZ)Z", at = @At("HEAD"))
    private void bench$write(ChunkTilePosc pos, int id, int data, boolean raw, CallbackInfoReturnable<Boolean> cir) {
        Reopen.write((Chunk) (Object) this, pos.x(), pos.y(), pos.z(), id, data);
    }

    @Inject(method = "setBlockData(Lnet/minecraft/core/world/pos/ChunkTilePosc;I)Z", at = @At("HEAD"))
    private void bench$data(ChunkTilePosc pos, int data, CallbackInfoReturnable<Boolean> cir) {
        Reopen.write((Chunk) (Object) this, pos.x(), pos.y(), pos.z(), -1, data);
    }

    @Inject(method = "onLoad", at = @At("HEAD"))
    private void bench$enter(CallbackInfo ci) {
        Reopen.entered((Chunk) (Object) this);
    }
}
