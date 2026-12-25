package dev.kxnar.bta.mixin.mesh;

import dev.kxnar.bta.mesh.SectionQuadBuilder;
import net.minecraft.client.render.LightingCache;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.util.helper.LightIndexHelper;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkCache;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = LightingCache.class, remap = false)
abstract class ModelLightMixin {
    @Unique
    private static final boolean opt$verifyModelLight = Boolean.getBoolean("btaopt.audit");

    @Unique
    private static int opt$combinedLights;

    // A single section lookup can answer the light and interior-surface
    // questions together. Keep BTA's full six-neighbour rule on a positive.
    @Redirect(
            method = "getLightIndex",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/WorldSource;getLightIndex(Lnet/minecraft/core/world/pos/TilePosc;I)B"),
            allow = 1)
    private byte opt$combined(WorldSource world, TilePosc pos, int emission) {
        SectionQuadBuilder m = SectionQuadBuilder.current();
        if (m != null) {
            int fast = m.lightIndex(world, pos, emission);
            if (fast != Integer.MIN_VALUE) {
                byte result = (byte) fast;
                if (opt$verifyModelLight && result != world.getLightIndex(pos, emission))
                    throw new AssertionError("mixed model light");
                return result;
            }
        }
        if (world.getClass() == ChunkCache.class
                && pos.getClass() == TilePos.class
                && pos.inBounds(world)
                && pos.y() < 256
                && ((ChunkCache) world).isChunkLoaded(pos)) {
            Chunk chunk = ((ChunkCache) world).getChunk(pos);
            if (chunk.getClass() == Chunk.class) {
                ChunkSection part = chunk.getSection(pos.y() >> 4);
                if (part.getClass() == ChunkSection.class) {
                    int i = ((pos.y() & 15) << 8) | ((pos.z() & 15) << 4) | (pos.x() & 15);
                    int id = part.blocks == null ? 0 : part.blocks[i] & 0x3fff;
                    if (!Blocks.getBlock(id).isLitInteriorSurface) {
                        byte light = part.lightData == null ? 0 : part.lightData[i];
                        byte result = LightIndexHelper.max(light, (byte) emission);
                        if (opt$verifyModelLight) {
                            if (result != world.getLightIndex(pos, emission)) throw new AssertionError("model light");
                            if (++opt$combinedLights == 10000) System.out.println("AUDIT combined model lights=10000");
                        }
                        return result;
                    }
                }
            }
        }
        return world.getLightIndex(pos, emission);
    }

    @Redirect(
            method = "getOpacity",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/WorldSource;getBlockType(Lnet/minecraft/core/world/pos/TilePosc;)Lnet/minecraft/core/block/Block;"),
            allow = 1)
    private Block<?> opt$opacityBlock(WorldSource world, TilePosc pos) {
        SectionQuadBuilder m = SectionQuadBuilder.current();
        if (m != null) {
            int fast = m.solidAt(world, pos);
            if (fast >= 0) {
                Block<?> proxy = fast == 0 ? Blocks.AIR : Blocks.STONE;
                if (opt$verifyModelLight
                        && proxy.solid() != world.getBlockType(pos).solid()) throw new AssertionError("mixed opacity");
                return proxy;
            }
        }
        return world.getBlockType(pos);
    }

    @Redirect(
            method = "calcBrightness",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/WorldSource;getBlockType(Lnet/minecraft/core/world/pos/TilePosc;)Lnet/minecraft/core/block/Block;"),
            allow = 1)
    private Block<?> opt$brightnessBlock(WorldSource world, TilePosc pos) {
        SectionQuadBuilder m = SectionQuadBuilder.current();
        if (m != null) {
            int fast = m.solidAt(world, pos);
            if (fast >= 0) {
                Block<?> proxy = fast == 0 ? Blocks.AIR : Blocks.STONE;
                if (opt$verifyModelLight
                        && proxy.getAmbientOcclusionStrength(world, pos)
                                != world.getBlockType(pos).getAmbientOcclusionStrength(world, pos))
                    throw new AssertionError("mixed brightness");
                return proxy;
            }
        }
        return world.getBlockType(pos);
    }
}
