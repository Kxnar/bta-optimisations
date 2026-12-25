package btaoptimisations.mixin.world;

import btaoptimisations.world.ChunkMemoryPool;
import com.llamalad7.mixinextras.sugar.Local;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import java.lang.reflect.Array;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoaderLegacy;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.chunk.reader.ChunkReader;
import net.minecraft.core.world.data.ChunkUnsignedByteArray;
import net.minecraft.core.world.pos.ChunkSectionTilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A section that gets its first block, data or light takes the array from the {@link ChunkMemoryPool}. */
@Mixin(value = ChunkSection.class, remap = false)
abstract class PooledArraysMixin {
    @Shadow
    public short[] blocks;

    @Shadow
    public ChunkUnsignedByteArray data;

    @Shadow
    public byte[] lightData;

    @Inject(method = "setBlockId", at = @At("HEAD"), allow = 1)
    private void opt$takeBlocks(ChunkSectionTilePosc pos, int id, CallbackInfo ci) {
        if (blocks == null && id != 0 && pos.inBounds()) blocks = ChunkMemoryPool.takeBlocks(true);
    }

    @Inject(method = "setData(Lnet/minecraft/core/world/pos/ChunkSectionTilePosc;I)V", at = @At("HEAD"), allow = 1)
    private void opt$takeData(ChunkSectionTilePosc pos, int value, CallbackInfo ci) {
        if (data == null && blocks != null && pos.inBounds()) data = ChunkMemoryPool.takeBlockData();
    }

    @Inject(method = "setLightLevel", at = @At("HEAD"), allow = 1)
    private void opt$takeLight(LightLayer layer, ChunkSectionTilePosc pos, int value, CallbackInfo ci) {
        if (lightData == null && pos.inBounds()) lightData = ChunkMemoryPool.takePage(true);
    }

    /**
     * Loading a saved column. It comes from the pool as well, and what is read gets copied into the arrays that it
     * has. Otherwise Java would have to clean up these, which are old and therefore expensive.
     */
    @Mixin(value = ChunkLoaderLegacy.class, remap = false)
    abstract static class Load {
        @Redirect(
                method = "loadChunkIntoWorldFromCompound",
                at =
                        @At(
                                value = "NEW",
                                target = "(Lnet/minecraft/core/world/World;II)Lnet/minecraft/core/world/chunk/Chunk;"),
                allow = 1)
        private static Chunk opt$takeColumn(World world, int x, int z) {
            return ChunkMemoryPool.takeChunk(world, x, z);
        }

        @Redirect(
                method = "loadChunkIntoWorldFromCompound",
                at =
                        @At(
                                value = "INVOKE",
                                target = "Lnet/minecraft/core/world/chunk/reader/ChunkReader;getHeightMap()[S"),
                allow = 1)
        private static short[] opt$keepHeights(ChunkReader reader, @Local Chunk chunk) {
            return opt$copy(reader.getHeightMap(), chunk.heightMap);
        }

        @Redirect(
                method = "loadChunkIntoWorldFromCompound",
                at =
                        @At(
                                value = "INVOKE",
                                target = "Lnet/minecraft/core/world/chunk/reader/ChunkReader;getTemperatureMap()[D"),
                allow = 1)
        private static double[] opt$keepTemperatures(ChunkReader reader, @Local Chunk chunk) {
            return opt$copy(reader.getTemperatureMap(), chunk.temperature);
        }

        @Redirect(
                method = "loadChunkIntoWorldFromCompound",
                at =
                        @At(
                                value = "INVOKE",
                                target = "Lnet/minecraft/core/world/chunk/reader/ChunkReader;getHumidityMap()[D"),
                allow = 1)
        private static double[] opt$keepHumidities(ChunkReader reader, @Local Chunk chunk) {
            return opt$copy(reader.getHumidityMap(), chunk.humidity);
        }

        @Redirect(
                method = "loadChunkSectionFromCompound",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/core/world/chunk/reader/ChunkReader;getBiomeMap(ILit/unimi/dsi/fastutil/ints/Int2ObjectMap;)[B"),
                allow = 1)
        private static byte[] opt$keepBiomes(
                ChunkReader reader,
                int y,
                Int2ObjectMap<String> names,
                ChunkSection section,
                ChunkReader sameReader,
                Int2ObjectMap<String> sameNames) {
            return opt$copy(reader.getBiomeMap(y, names), section.biome);
        }

        /** The second array with the content of the first, or the first if they do not have the same size. */
        @Unique
        private static <A> A opt$copy(A from, A to) {
            if (from == null || to == null || Array.getLength(from) != Array.getLength(to)) return from;
            System.arraycopy(from, 0, to, 0, Array.getLength(to));
            return to;
        }
    }
}
