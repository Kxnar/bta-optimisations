package dev.kxnar.bta.mixin.mesh;

import dev.kxnar.bta.mesh.SectionQuadBuilder;
import dev.kxnar.bta.world.BlockCells;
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

/**
 * Light and solidity of the blocks around a face, as {@code LightingCache} asks for them. While we build a
 * section, {@link SectionQuadBuilder} has them in arrays.
 */
@Mixin(value = LightingCache.class, remap = false)
abstract class ModelLightMixin {
    @Unique
    private static final boolean opt$audit = Boolean.getBoolean("btaopt.audit");

    @Unique
    private static int opt$combinedLights;

    /**
     * BTA looks at the block to see if it takes its light from its neighbours, as stairs do, and then looks up
     * the light. For all other blocks both can be read from the section at once.
     */
    @Redirect(
            method = "getLightIndex",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/WorldSource;getLightIndex(Lnet/minecraft/core/world/pos/TilePosc;I)B"),
            allow = 1)
    private byte opt$light(WorldSource world, TilePosc pos, int emission) {
        SectionQuadBuilder builder = SectionQuadBuilder.current();
        if (builder != null) {
            int known = builder.lightIndex(world, pos, emission);
            if (known != Integer.MIN_VALUE) {
                byte result = (byte) known;
                if (opt$audit && result != world.getLightIndex(pos, emission))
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
                    int i = BlockCells.index(pos.x(), pos.y(), pos.z());
                    int id = BlockCells.id(part.blocks, i);
                    if (!Blocks.getBlock(id).isLitInteriorSurface) {
                        byte light = part.lightData == null ? 0 : part.lightData[i];
                        byte result = LightIndexHelper.max(light, (byte) emission);
                        if (opt$audit) {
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

    // The next two only ask the block whether it is solid, so any block that is as solid will do.

    @Redirect(
            method = "getOpacity",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/WorldSource;getBlockType(Lnet/minecraft/core/world/pos/TilePosc;)Lnet/minecraft/core/block/Block;"),
            allow = 1)
    private Block<?> opt$opacityBlock(WorldSource world, TilePosc pos) {
        SectionQuadBuilder builder = SectionQuadBuilder.current();
        if (builder != null) {
            int known = builder.solidAt(world, pos);
            if (known >= 0) {
                Block<?> like = known == 0 ? Blocks.AIR : Blocks.STONE;
                if (opt$audit && like.solid() != world.getBlockType(pos).solid())
                    throw new AssertionError("mixed opacity");
                return like;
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
        SectionQuadBuilder builder = SectionQuadBuilder.current();
        if (builder != null) {
            int known = builder.solidAt(world, pos);
            if (known >= 0) {
                Block<?> like = known == 0 ? Blocks.AIR : Blocks.STONE;
                if (opt$audit
                        && like.getAmbientOcclusionStrength(world, pos)
                                != world.getBlockType(pos).getAmbientOcclusionStrength(world, pos))
                    throw new AssertionError("mixed brightness");
                return like;
            }
        }
        return world.getBlockType(pos);
    }
}
