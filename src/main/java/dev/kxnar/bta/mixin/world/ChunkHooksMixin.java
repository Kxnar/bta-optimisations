package dev.kxnar.bta.mixin.world;

import dev.kxnar.bta.world.ChunkHooks;
import dev.kxnar.bta.worldgen.WorkerWorld;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.ChunkTilePosc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = Chunk.class, remap = false)
abstract class ChunkHooksMixin implements ChunkHooks {
    @Shadow
    @Final
    @Mutable
    public World world;

    @Unique
    private int opt$edits;

    @Unique
    private boolean opt$quiet;

    @Override
    public void btaopt$world(World world) {
        this.world = world;
    }

    @Override
    public int btaopt$edits() {
        return opt$edits;
    }

    @Override
    public void btaopt$edited() {
        opt$edits++;
    }

    @Override
    public boolean btaopt$quiet() {
        return opt$quiet;
    }

    @Override
    public void btaopt$quiet(boolean value) {
        opt$quiet = value;
    }

    @Unique
    private volatile byte[] opt$embers;

    @Override
    public byte[] btaopt$embers() {
        return opt$embers;
    }

    @Override
    public void btaopt$embers(byte[] light) {
        opt$embers = light;
    }

    @Override
    public void btaopt$reset() {
        opt$edits = 0;
        opt$quiet = false;
        opt$embers = null;
    }

    @Inject(
            method = "setBlockIdData(Lnet/minecraft/core/world/pos/ChunkTilePosc;IIZ)Z",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/ChunkSection;setBlockId(Lnet/minecraft/core/world/pos/ChunkSectionTilePosc;I)V"),
            allow = 1)
    private void opt$edit(ChunkTilePosc pos, int id, int data, boolean raw, CallbackInfoReturnable<Boolean> cir) {
        opt$edits++;
    }

    // A worker lights the whole column once its surroundings are final.
    @Inject(method = "checkForLightGaps", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$prepared(CallbackInfo ci) {
        if (world instanceof WorkerWorld) ci.cancel();
    }

    @Inject(method = "lightGaps", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$gaps(int x, int z, CallbackInfo ci) {
        if (!(world instanceof WorkerWorld site)) return;
        ci.cancel();
        site.heightChanged((Chunk) (Object) this, x, z);
    }
}
