package btaoptimisations.mixin.save;

import btaoptimisations.save.NbtLightPages;
import net.minecraft.core.world.chunk.ChunkLoaderLegacy;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.chunk.writer.ChunkWriter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Saves the light of a section with {@link NbtLightPages}. */
@Mixin(value = ChunkLoaderLegacy.class, remap = false)
abstract class SavedLightMixin {
    @Inject(
            method = "storeChunkSectionInCompound",
            at =
                    @At(
                            value = "FIELD",
                            ordinal = 0,
                            target = "Lnet/minecraft/core/world/chunk/ChunkSection;lightData:[B"),
            cancellable = true,
            allow = 1)
    private static void opt$light(ChunkSection section, ChunkWriter writer, CallbackInfo ci) {
        if (NbtLightPages.storeSection(section, writer)) ci.cancel();
    }
}
