package btaoptimisations.mixin.save;

import btaoptimisations.save.WorldCloser;
import net.minecraft.core.world.ProgressListener;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Saving a world that is being left goes through {@link WorldCloser}. */
@Mixin(value = World.class, remap = false)
abstract class SaveChunksMixin {
    @Redirect(
            method = "saveWorld",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/provider/ChunkProvider;saveChunks(ZLnet/minecraft/core/world/ProgressListener;)Z"),
            allow = 1)
    private boolean opt$save(ChunkProvider provider, boolean immediate, ProgressListener progress) {
        return WorldCloser.saveChunks((World) (Object) this, provider, immediate, progress);
    }
}
