package dev.kxnar.bta.mixin;

import dev.kxnar.bta.LightPages;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.chunk.writer.ChunkWriter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ChunkLoaderLegacy.class, remap = false)
abstract class LightPagesMixin {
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
        if (LightPages.section(section, writer)) ci.cancel();
    }
}
