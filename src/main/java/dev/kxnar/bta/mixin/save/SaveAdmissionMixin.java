package dev.kxnar.bta.mixin.save;

import dev.kxnar.bta.save.ChunkSaveBatch;
import net.minecraft.core.world.ProgressListener;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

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
        return ChunkSaveBatch.admit((World) (Object) this, provider, immediate, progress);
    }
}
