package dev.kxnar.bta.mixin.save;

import com.mojang.nbt.NbtIo;
import com.mojang.nbt.tags.CompoundTag;
import dev.kxnar.bta.save.NbtArrayCodec;
import dev.kxnar.bta.save.NbtLightPages;
import dev.kxnar.bta.save.RegionInput;
import dev.kxnar.bta.save.WorldCloser;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.File;
import java.io.IOException;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoaderRegion;
import net.minecraft.core.world.save.LevelData;
import net.minecraft.core.world.save.mcregion.RegionFileCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = ChunkLoaderRegion.class, remap = false)
abstract class ChunkReadMixin {
    @Redirect(
            method = "saveChunk",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/ChunkLoaderLegacy;storeChunkInCompound(Lnet/minecraft/core/world/chunk/Chunk;Lnet/minecraft/core/world/World;Lcom/mojang/nbt/tags/CompoundTag;)V"),
            allow = 1)
    private void opt$store(Chunk chunk, World world, CompoundTag tag) {
        NbtLightPages.store(chunk, world, tag);
    }

    @Redirect(
            method = "saveChunk",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lcom/mojang/nbt/NbtIo;write(Lcom/mojang/nbt/tags/CompoundTag;Ljava/io/DataOutput;)V"),
            allow = 1)
    private void opt$write(CompoundTag tag, DataOutput output) throws IOException {
        NbtLightPages.write(tag, output);
    }

    @Redirect(
            method = "saveChunk",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/save/mcregion/RegionFileCache;getSizeDelta(Ljava/io/File;II)I"),
            allow = 1)
    private int opt$delta(File dir, int x, int z) {
        return WorldCloser.isCapturing() ? 0 : RegionFileCache.getSizeDelta(dir, x, z);
    }

    @Redirect(
            method = "saveChunk",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/save/LevelData;setSizeOnDisk(J)V"),
            allow = 1)
    private void opt$account(LevelData data, long size) {
        WorldCloser.setSizeOnDisk(data, size);
    }

    // The region code has already copied the compressed sector into a private byte array.
    // This call consumes the stream once, including on corrupt NBT. Close native zlib promptly.
    @Redirect(
            method = "loadChunk",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lcom/mojang/nbt/NbtIo;read(Ljava/io/DataInput;)Lcom/mojang/nbt/tags/CompoundTag;"),
            allow = 1)
    private CompoundTag opt$read(DataInput input) throws IOException {
        if (!(input instanceof DataInputStream source)) return NbtIo.read(input);
        try (source) {
            return source instanceof RegionInput.Source zlib ? zlib.readTag() : NbtArrayCodec.read(source);
        }
    }
}
