package dev.kxnar.bta.mixin.world;

import dev.kxnar.bta.world.ChunkMemoryPool;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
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
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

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
    private void opt$blocks(ChunkSectionTilePosc pos, int id, CallbackInfo ci) {
        if (blocks == null && id != 0 && pos.inBounds()) blocks = ChunkMemoryPool.takeBlocks(true);
    }

    @Inject(method = "setData(Lnet/minecraft/core/world/pos/ChunkSectionTilePosc;I)V", at = @At("HEAD"), allow = 1)
    private void opt$data(ChunkSectionTilePosc pos, int value, CallbackInfo ci) {
        if (data == null && blocks != null && pos.inBounds()) data = ChunkMemoryPool.takeBlockData();
    }

    @Inject(method = "setLightLevel", at = @At("HEAD"), allow = 1)
    private void opt$light(LightLayer layer, ChunkSectionTilePosc pos, int value, CallbackInfo ci) {
        if (lightData == null && pos.inBounds()) lightData = ChunkMemoryPool.takePage(true);
    }

    /** Reuse pooled Chunk shells and their old-gen height/climate/biome arrays when loading from disk. */
    @Mixin(value = ChunkLoaderLegacy.class, remap = false)
    abstract static class Load {
        @Unique
        private static final ThreadLocal<Chunk> opt$loading = new ThreadLocal<>();

        @Redirect(
                method = "loadChunkIntoWorldFromCompound",
                at =
                        @At(
                                value = "NEW",
                                target = "(Lnet/minecraft/core/world/World;II)Lnet/minecraft/core/world/chunk/Chunk;"),
                allow = 1)
        private static Chunk opt$chunk(World world, int x, int z) {
            Chunk chunk = ChunkMemoryPool.takeChunk(world, x, z);
            opt$loading.set(chunk);
            return chunk;
        }

        @Redirect(
                method = "loadChunkIntoWorldFromCompound",
                at =
                        @At(
                                value = "INVOKE",
                                target = "Lnet/minecraft/core/world/chunk/reader/ChunkReader;getHeightMap()[S"),
                allow = 1)
        private static short[] opt$height(ChunkReader reader) {
            short[] src = reader.getHeightMap();
            Chunk chunk = opt$loading.get();
            if (src != null && chunk != null && src.length == 256 && chunk.heightMap.length == 256) {
                System.arraycopy(src, 0, chunk.heightMap, 0, 256);
                return chunk.heightMap;
            }
            return src;
        }

        @Redirect(
                method = "loadChunkIntoWorldFromCompound",
                at =
                        @At(
                                value = "INVOKE",
                                target = "Lnet/minecraft/core/world/chunk/reader/ChunkReader;getTemperatureMap()[D"),
                allow = 1)
        private static double[] opt$temp(ChunkReader reader) {
            double[] src = reader.getTemperatureMap();
            Chunk chunk = opt$loading.get();
            if (src != null && chunk != null && src.length == 256 && chunk.temperature.length == 256) {
                System.arraycopy(src, 0, chunk.temperature, 0, 256);
                return chunk.temperature;
            }
            return src;
        }

        @Redirect(
                method = "loadChunkIntoWorldFromCompound",
                at =
                        @At(
                                value = "INVOKE",
                                target = "Lnet/minecraft/core/world/chunk/reader/ChunkReader;getHumidityMap()[D"),
                allow = 1)
        private static double[] opt$humid(ChunkReader reader) {
            double[] src = reader.getHumidityMap();
            Chunk chunk = opt$loading.get();
            if (src != null && chunk != null && src.length == 256 && chunk.humidity.length == 256) {
                System.arraycopy(src, 0, chunk.humidity, 0, 256);
                return chunk.humidity;
            }
            return src;
        }

        @Inject(method = "loadChunkIntoWorldFromCompound", at = @At("RETURN"), allow = 1)
        private static void opt$done(CallbackInfoReturnable<Chunk> cir) {
            opt$loading.set(null);
        }

        @Redirect(
                method = "loadChunkSectionFromCompound",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/core/world/chunk/reader/ChunkReader;getBiomeMap(ILit/unimi/dsi/fastutil/ints/Int2ObjectMap;)[B"),
                allow = 1)
        private static byte[] opt$biome(
                ChunkReader reader,
                int y,
                Int2ObjectMap<String> names,
                ChunkSection section,
                ChunkReader ignoredReader,
                Int2ObjectMap<String> ignoredNames) {
            byte[] src = reader.getBiomeMap(y, names);
            if (src != null && src.length == 512 && section.biome.length == 512) {
                System.arraycopy(src, 0, section.biome, 0, 512);
                return section.biome;
            }
            return src;
        }
    }
}
