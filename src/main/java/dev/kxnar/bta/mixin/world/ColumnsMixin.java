package dev.kxnar.bta.mixin.world;

import dev.kxnar.bta.lighting.LiveLightingEngine;
import dev.kxnar.bta.world.ColumnHeights;
import dev.kxnar.bta.world.LoadedChunkLookup;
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
abstract class ColumnsMixin {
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
    private void opt$gaps(Chunk c, int x, int z) {
        if (x < 1
                || x > 14
                || z < 1
                || z > 14
                || c.getClass() != Chunk.class
                || c.world.getClass() != WorldClient.class
                || c.pos.x < -2_000_000
                || c.pos.x >= 2_000_000
                || c.pos.z < -2_000_000
                || c.pos.z >= 2_000_000
                || c.world.getLightingEngine().getClass() != LightingEngineLegacy.class
                        && !(c.world.getLightingEngine() instanceof LiveLightingEngine)
                || !(c.world.getChunkProvider() instanceof LoadedChunkLookup provider)
                || provider.btaopt$hit(c.pos) != c) {
            lightGaps(x, z);
            return;
        }
        int pos = x | (z << 4), y = c.heightMap[pos];
        int wx = (c.pos.x << 4) + x, wz = (c.pos.z << 4) + z;
        opt$gap(c, wx - 1, wz, y, c.heightMap[pos - 1]);
        opt$gap(c, wx + 1, wz, y, c.heightMap[pos + 1]);
        opt$gap(c, wx, wz - 1, y, c.heightMap[pos - 16]);
        opt$gap(c, wx, wz + 1, y, c.heightMap[pos + 16]);
    }

    @Unique
    private static void opt$gap(Chunk c, int x, int z, int y, int neighbour) {
        if (opt$auditGaps && neighbour != c.world.getHeightValue(x, z)) throw new AssertionError("height drift");
        if (neighbour == y) return;
        c.world
                .getLightingEngine()
                .scheduleLightingUpdate(LightLayer.Sky, x, Math.min(y, neighbour), z, x, Math.max(y, neighbour), z);
        c.isModified = true;
    }

    @Unique
    private boolean opt$ordinary() {
        if ((Object) this instanceof Chunk c && c.getClass() == Chunk.class) {
            for (ChunkSection section : sections) if (section.getClass() != ChunkSection.class) return false;
            return true;
        }
        return false;
    }

    @Inject(method = "recalcHeightmapOnly", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$height(CallbackInfo ci) {
        if (!opt$ordinary()) return;
        Chunk c = (Chunk) (Object) this;
        c.averageBlockHeight = ColumnHeights.heights(sections, Blocks.lightBlock, c.heightMap);
        c.isModified = true;
        ci.cancel();
    }

    @Inject(method = "recalcHeightmapAndLightmap", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$light(CallbackInfo ci) {
        if (!opt$ordinary()) return;
        Chunk c = (Chunk) (Object) this;
        c.recalcHeightmapOnly();
        if (!c.world.getWorldType().hasCeiling()) ColumnHeights.sky(sections, Blocks.lightBlock);
        c.isModified = true;
        ci.cancel();
    }
}
