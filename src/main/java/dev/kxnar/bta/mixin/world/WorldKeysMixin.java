package dev.kxnar.bta.mixin.world;

import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.world.ChunkStreamer;
import dev.kxnar.bta.world.LoadedChunkLookup;
import dev.kxnar.bta.worldgen.WorkerWorld;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import net.minecraft.core.world.pos.ChunkPos;
import net.minecraft.core.world.pos.ChunkPosc;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Owner-local cache of immutable ChunkPos keys for the pinned threaded provider.
 * Precomputing the provider check once avoids repeated virtual checks and
 * unstable_if deoptimizations when the chunk generation thread queries World.
 */
@Mixin(value = World.class, remap = false)
abstract class WorldKeysMixin {
    @Shadow
    @Final
    private ChunkProvider chunkProvider;

    @Shadow
    public boolean findingSpawnPoint;

    @Unique
    private final Thread opt$reader = Thread.currentThread();

    @Unique
    private ChunkPos[] opt$keys;

    @Unique
    private LoadedChunkLookup opt$area;

    @Unique
    private ChunkStreamer opt$stream;

    @Redirect(
            method = "getChunk(Lnet/minecraft/core/world/pos/ChunkPosc;)Lnet/minecraft/core/world/chunk/Chunk;",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/provider/ChunkProvider;provideChunk(Lnet/minecraft/core/world/pos/ChunkPosc;Z)Lnet/minecraft/core/world/chunk/Chunk;"),
            allow = 1)
    private Chunk opt$get(ChunkProvider provider, ChunkPosc key, boolean priority) {
        if (opt$area != null && key instanceof ChunkPos pos) {
            Chunk hit = opt$area.btaopt$hit(pos);
            if (hit != null) return hit;
        }
        return provider.provideChunk(key, priority);
    }

    @Redirect(
            method = "isChunkLoaded(Lnet/minecraft/core/world/pos/ChunkPosc;)Z",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/provider/ChunkProvider;isChunkLoaded(Lnet/minecraft/core/world/pos/ChunkPosc;)Z"),
            allow = 1)
    private boolean opt$test(ChunkProvider provider, ChunkPosc key) {
        if (opt$area != null && opt$stream != null && !findingSpawnPoint && opt$stream.onGameThread())
            return opt$stream.findOwned(key.x(), key.z()) != null;
        return opt$area != null && key instanceof ChunkPos pos && opt$area.btaopt$hit(pos) != null
                || provider.isChunkLoaded(key);
    }

    @Inject(
            method =
                    "<init>(Lnet/minecraft/core/world/Dimension;Lnet/minecraft/core/world/save/LevelStorage;Lnet/minecraft/core/world/settings/WorldConfiguration;Lnet/minecraft/core/world/save/LevelData;Lnet/minecraft/core/world/save/DimensionData;)V",
            at =
                    @At(
                            value = "FIELD",
                            target =
                                    "Lnet/minecraft/core/world/World;chunkProvider:Lnet/minecraft/core/world/chunk/provider/ChunkProvider;",
                            opcode = 181,
                            shift = At.Shift.AFTER),
            allow = 1)
    private void opt$initKeys(CallbackInfo ci) {
        if (((Object) this).getClass() == WorldClient.class
                && chunkProvider != null
                && chunkProvider instanceof ChunkStreamer stream) {
            opt$keys = new ChunkPos[4096];
            opt$stream = stream;
            if (!Boolean.getBoolean("btaopt.disable.directKeys")) opt$area = stream;
        } else if ((Object) this instanceof WorkerWorld) {
            opt$keys = new ChunkPos[64];
        }
    }

    @Redirect(
            method = {
                "getChunk(Lnet/minecraft/core/world/pos/TilePosc;)Lnet/minecraft/core/world/chunk/Chunk;",
                "isBlockLoaded(Lnet/minecraft/core/world/pos/TilePosc;)Z"
            },
            at =
                    @At(
                            value = "NEW",
                            target =
                                    "(Lnet/minecraft/core/world/pos/TilePosc;)Lnet/minecraft/core/world/pos/ChunkPos;"),
            require = 2,
            allow = 2)
    private ChunkPos opt$tile(TilePosc pos) {
        return opt$lookup(pos.x() >> 4, pos.z() >> 4);
    }

    @Redirect(
            method = {"getChunkFromChunkCoords", "isChunkLoaded(II)Z"},
            at = @At(value = "NEW", target = "(II)Lnet/minecraft/core/world/pos/ChunkPos;"),
            require = 2,
            allow = 2)
    private ChunkPos opt$column(int x, int z) {
        return opt$lookup(x, z);
    }

    @Unique
    private ChunkPos opt$lookup(int x, int z) {
        ChunkPos[] table;
        if ((table = opt$keys) == null
                || (opt$stream != null ? !opt$stream.onGameThread() : TickSlicer.logicalThread() != opt$reader))
            return new ChunkPos(x, z);
        int mask = table.length == 64 ? 7 : 63, shift = table.length == 64 ? 3 : 6;
        int slot = (x & mask) | ((z & mask) << shift);
        ChunkPos key = table[slot];
        if (key != null && key.x == x && key.z == z) return key;
        return opt$fill(table, slot, x, z);
    }

    @Unique
    private static ChunkPos opt$fill(ChunkPos[] table, int slot, int x, int z) {
        ChunkPos key = new ChunkPos(x, z);
        table[slot] = key;
        return key;
    }
}
