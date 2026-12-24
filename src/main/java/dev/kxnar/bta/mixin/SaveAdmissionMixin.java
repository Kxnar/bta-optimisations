package dev.kxnar.bta.mixin;

import dev.kxnar.bta.SaveBatch;
import net.minecraft.core.world.ProgressListener;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value = World.class, remap = false)
abstract class SaveAdmissionMixin {
    @Redirect(
            method = "saveWorld",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/provider/ChunkProvider;saveChunks(ZLnet/minecraft/core/world/ProgressListener;)Z"),
            allow = 1)
    private boolean opt$admit(ChunkProvider provider, boolean immediate, ProgressListener progress) {
        return SaveBatch.admit((World) (Object) this, provider, immediate, progress);
    }
}
