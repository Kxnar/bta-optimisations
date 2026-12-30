package dev.kxnar.bta.mixin.world;

import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.startup.Audit;
import dev.kxnar.bta.world.ChunkStreamer;
import dev.kxnar.bta.worldgen.WorkerWorld;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import net.minecraft.core.world.pos.ChunkPos;
import net.minecraft.core.world.pos.ChunkPosc;
import net.minecraft.core.world.pos.TilePosc;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Asking a world for a chunk or a block. BTA creates an object for the position of the column every time, and
 * looks for it in a hash map. Here the world remembers these objects, and a {@link ChunkStreamer} finds the
 * column in an array.
 */
@Mixin(value = World.class, remap = false)
abstract class ChunkAccessMixin {
    @Shadow
    @Final
    private ChunkProvider chunkProvider;

    @Shadow
    public boolean findingSpawnPoint;

    /** Only this thread uses the remembered positions. */
    @Unique
    private final Thread opt$owner = Thread.currentThread();

    /** The last positions by their lowest bits, for a square of columns that is this wide. */
    @Unique
    private ChunkPos[] opt$positions;

    @Unique
    private int opt$width;

    /** The provider, if it is ours. */
    @Unique
    private ChunkStreamer opt$stream;

    @Inject(
            method =
                    "<init>(Lnet/minecraft/core/world/Dimension;Lnet/minecraft/core/world/save/LevelStorage;Lnet/minecraft/core/world/settings/WorldConfiguration;Lnet/minecraft/core/world/save/LevelData;Lnet/minecraft/core/world/save/DimensionData;)V",
            at =
                    @At(
                            value = "FIELD",
                            target =
                                    "Lnet/minecraft/core/world/World;chunkProvider:Lnet/minecraft/core/world/chunk/provider/ChunkProvider;",
                            opcode = Opcodes.PUTFIELD,
                            shift = At.Shift.AFTER),
            allow = 1)
    private void opt$begin(CallbackInfo ci) {
        if (((Object) this).getClass() == WorldClient.class && chunkProvider instanceof ChunkStreamer stream) {
            opt$stream = stream;
            opt$width = 64;
        } else if ((Object) this instanceof WorkerWorld) opt$width = 8;
        else return;
        opt$positions = new ChunkPos[opt$width * opt$width];
    }

    @Redirect(
            method = "getChunk(Lnet/minecraft/core/world/pos/ChunkPosc;)Lnet/minecraft/core/world/chunk/Chunk;",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/provider/ChunkProvider;provideChunk(Lnet/minecraft/core/world/pos/ChunkPosc;Z)Lnet/minecraft/core/world/chunk/Chunk;"),
            allow = 1)
    private Chunk opt$getChunk(ChunkProvider provider, ChunkPosc position, boolean priority) {
        Chunk loaded = opt$stream == null ? null : opt$stream.find(position.x(), position.z());
        return loaded != null ? loaded : provider.provideChunk(position, priority);
    }

    @Redirect(
            method = "isChunkLoaded(Lnet/minecraft/core/world/pos/ChunkPosc;)Z",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/chunk/provider/ChunkProvider;isChunkLoaded(Lnet/minecraft/core/world/pos/ChunkPosc;)Z"),
            allow = 1)
    private boolean opt$isLoaded(ChunkProvider provider, ChunkPosc position) {
        if (opt$stream != null && !findingSpawnPoint && opt$stream.onGameThread())
            return opt$stream.findOnGameThread(position.x(), position.z()) != null;
        return provider.isChunkLoaded(position);
    }

    @Redirect(
            method = "updateEntityWithOptionalForce",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/World;areBlocksLoaded(IIIIII)Z"),
            allow = 1)
    private boolean opt$canTick(World world, int x0, int y0, int z0, int x1, int y1, int z1) {
        if (opt$stream == null
                || findingSpawnPoint
                || !opt$stream.onGameThread()
                || (x1 >> 4) - (x0 >> 4) != 4
                || (z1 >> 4) - (z0 >> 4) != 4) return world.areBlocksLoaded(x0, y0, z0, x1, y1, z1);
        boolean ready = opt$stream.canTickAt(x1 >> 4, z1 >> 4);
        if (Audit.ON) Audit.check("loaded areas for entities", ready == world.areBlocksLoaded(x0, y0, z0, x1, y1, z1));
        return ready;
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
    private ChunkPos opt$positionOfBlock(TilePosc block) {
        return opt$position(block.x() >> 4, block.z() >> 4);
    }

    @Redirect(
            method = {"getChunkFromChunkCoords", "isChunkLoaded(II)Z"},
            at = @At(value = "NEW", target = "(II)Lnet/minecraft/core/world/pos/ChunkPos;"),
            require = 2,
            allow = 2)
    private ChunkPos opt$position(int x, int z) {
        ChunkPos[] known = opt$positions;
        if (known == null || !opt$onOwnThread()) return new ChunkPos(x, z);
        // The width is a power of two, so width - 1 has a 1 in every bit below it, and & leaves the remainder. Also of
        // negative numbers: with a width of 8, both 7 and -1 give 7.
        int slot = (x & opt$width - 1) + (z & opt$width - 1) * opt$width;
        ChunkPos position = known[slot];
        if (position == null || position.x != x || position.z != z) known[slot] = position = new ChunkPos(x, z);
        return position;
    }

    @Unique
    private boolean opt$onOwnThread() {
        return opt$stream != null ? opt$stream.onGameThread() : TickSlicer.logicalThread() == opt$owner;
    }
}
