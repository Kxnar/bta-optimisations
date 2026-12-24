package dev.kxnar.bta.mixin.world;

import dev.kxnar.bta.lighting.LiveLightingEngine;
import dev.kxnar.bta.world.ChunkStreamer;
import dev.kxnar.bta.world.ColumnHeights;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.lighting.LightingEngineLegacy;
import net.minecraft.core.world.pos.ChunkSectionTilePos;
import net.minecraft.core.world.pos.ChunkTilePosc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Chunk.class, remap = false)
abstract class ColumnHeightsMixin {
    @Shadow
    @Final
    protected ChunkSection[] sections;

    @Unique
    private static final boolean opt$auditGaps = Boolean.getBoolean("btaopt.audit");

    @Unique
    private static final ThreadLocal<ChunkSectionTilePos> opt$sectionPos =
            ThreadLocal.withInitial(ChunkSectionTilePos::new);

    // The four exact section accessors consume their cursor synchronously.
    // Only the world position can escape to a block's removal/placement code.
    @Redirect(
            method = "setBlockIdData(Lnet/minecraft/core/world/pos/ChunkTilePosc;IIZ)Z",
            at =
                    @At(
                            value = "NEW",
                            target =
                                    "(Lnet/minecraft/core/world/pos/ChunkTilePosc;)Lnet/minecraft/core/world/pos/ChunkSectionTilePos;"),
            require = 4,
            allow = 4)
    private ChunkSectionTilePos opt$writeCursor(ChunkTilePosc pos) {
        int section = pos.y() >> 4;
        if (((Object) this).getClass() != Chunk.class
                || section < 0
                || section >= sections.length
                || sections[section].getClass() != ChunkSection.class) return new ChunkSectionTilePos(pos);
        return opt$sectionPos.get().set(pos);
    }

    @Shadow
    private void lightGaps(int x, int z) {
        throw new AssertionError();
    }

    // All four height reads in an interior cross touch the same resident.
    // isBlockLoaded sets the provider's last key before getChunk, so this
    // operation must never trigger decoration. Boundaries retain the real walk.
    @Redirect(
            method = {"checkForLightGaps", "setBlockIdData(Lnet/minecraft/core/world/pos/ChunkTilePosc;IIZ)Z"},
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/chunk/Chunk;lightGaps(II)V"),
            require = 2,
            allow = 2)
    private void opt$gaps(Chunk chunk, int x, int z) {
        if (x < 1
                || x > 14
                || z < 1
                || z > 14
                || chunk.getClass() != Chunk.class
                || chunk.world.getClass() != WorldClient.class
                || chunk.pos.x < -2_000_000
                || chunk.pos.x >= 2_000_000
                || chunk.pos.z < -2_000_000
                || chunk.pos.z >= 2_000_000
                || chunk.world.getLightingEngine().getClass() != LightingEngineLegacy.class
                        && !(chunk.world.getLightingEngine() instanceof LiveLightingEngine)
                || !(chunk.world.getChunkProvider() instanceof ChunkStreamer provider)
                || provider.find(chunk.pos.x, chunk.pos.z) != chunk) {
            lightGaps(x, z);
            return;
        }
        int pos = x | (z << 4), y = chunk.heightMap[pos];
        int wx = (chunk.pos.x << 4) + x, wz = (chunk.pos.z << 4) + z;
        opt$gap(chunk, wx - 1, wz, y, chunk.heightMap[pos - 1]);
        opt$gap(chunk, wx + 1, wz, y, chunk.heightMap[pos + 1]);
        opt$gap(chunk, wx, wz - 1, y, chunk.heightMap[pos - 16]);
        opt$gap(chunk, wx, wz + 1, y, chunk.heightMap[pos + 16]);
    }

    @Unique
    private static void opt$gap(Chunk chunk, int x, int z, int y, int neighbour) {
        if (opt$auditGaps && neighbour != chunk.world.getHeightValue(x, z)) throw new AssertionError("height drift");
        if (neighbour == y) return;
        chunk.world
                .getLightingEngine()
                .scheduleLightingUpdate(LightLayer.Sky, x, Math.min(y, neighbour), z, x, Math.max(y, neighbour), z);
        chunk.isModified = true;
    }

    @Unique
    private boolean opt$ordinary() {
        if ((Object) this instanceof Chunk chunk && chunk.getClass() == Chunk.class) {
            for (ChunkSection section : sections) if (section.getClass() != ChunkSection.class) return false;
            return true;
        }
        return false;
    }

    @Inject(method = "recalcHeightmapOnly", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$height(CallbackInfo ci) {
        if (!opt$ordinary()) return;
        Chunk chunk = (Chunk) (Object) this;
        chunk.averageBlockHeight = ColumnHeights.heights(sections, Blocks.lightBlock, chunk.heightMap);
        chunk.isModified = true;
        ci.cancel();
    }

    @Inject(method = "recalcHeightmapAndLightmap", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$light(CallbackInfo ci) {
        if (!opt$ordinary()) return;
        Chunk chunk = (Chunk) (Object) this;
        chunk.recalcHeightmapOnly();
        if (!chunk.world.getWorldType().hasCeiling()) ColumnHeights.sky(sections, Blocks.lightBlock);
        chunk.isModified = true;
        ci.cancel();
    }
}
