package dev.kxnar.bta.mixin.world;

import dev.kxnar.bta.world.BlockCells;
import dev.kxnar.bta.world.ChunkStreamer;
import dev.kxnar.bta.world.LoadedChunkLookup;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.NextTickListEntry;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keep both Java sets, delays, entry IDs, immediate updates and the 1,000-entry boundary. */
@Mixin(value = World.class, remap = false)
abstract class ScheduleMixin {
    @Unique
    private static final boolean opt$checkSchedule = Boolean.getBoolean("btaopt.audit");

    @Unique
    private static int opt$removedTicks;

    @Shadow
    @Final
    @Mutable
    private Set<NextTickListEntry> tickNextTickSet;

    // Pre-sized open-addressed set on WorldClient: eliminates HashMap.resize stalls, HashMap$Node
    // allocations, and bucket collisions from NextTickListEntry.hashCode()'s low-bit block ID shift.
    @Inject(
            method =
                    "<init>(Lnet/minecraft/core/world/Dimension;Lnet/minecraft/core/world/save/LevelStorage;Lnet/minecraft/core/world/settings/WorldConfiguration;Lnet/minecraft/core/world/save/LevelData;Lnet/minecraft/core/world/save/DimensionData;)V",
            at = @At("RETURN"),
            allow = 1)
    private void opt$tickSet(CallbackInfo ci) {
        if (((Object) this).getClass() == WorldClient.class && tickNextTickSet.isEmpty())
            tickNextTickSet = new ObjectOpenHashSet<>(16384);
    }

    @Unique
    private boolean opt$ordinary(Set<?> entries, Object value) {
        Class<?> kind = entries.getClass();
        return entries == tickNextTickSet
                && (kind == ObjectOpenHashSet.class || kind == HashSet.class)
                && value.getClass() == NextTickListEntry.class
                && ((NextTickListEntry) value).block.getClass() == Block.class;
    }

    // These are adjacent contains/add calls on a private set, after delay assignment.
    // Do not change the distinct immediate-update guard at ordinal zero.
    @Redirect(
            method = "scheduleBlockUpdate(Lnet/minecraft/core/world/pos/TilePosc;Lnet/minecraft/core/block/Block;J)V",
            at = @At(value = "INVOKE", ordinal = 1, target = "Ljava/util/Set;contains(Ljava/lang/Object;)Z"),
            allow = 1)
    private boolean opt$reserve(Set<NextTickListEntry> entries, Object value) {
        return opt$ordinary(entries, value) ? !entries.add((NextTickListEntry) value) : entries.contains(value);
    }

    @Redirect(
            method = "scheduleBlockUpdate(Lnet/minecraft/core/world/pos/TilePosc;Lnet/minecraft/core/block/Block;J)V",
            at = @At(value = "INVOKE", ordinal = 1, target = "Ljava/util/Set;add(Ljava/lang/Object;)Z"),
            allow = 1)
    private boolean opt$publish(Set<NextTickListEntry> entries, Object value) {
        return opt$ordinary(entries, value) || entries.add((NextTickListEntry) value);
    }

    // Java just read first() and compared its deadline. No callback intervenes.
    @Redirect(
            method = "tickPendingTicks",
            at = @At(value = "INVOKE", target = "Ljava/util/TreeSet;remove(Ljava/lang/Object;)Z"),
            allow = 1)
    private boolean opt$pop(TreeSet<NextTickListEntry> queue, Object entry) {
        if (queue.getClass() != TreeSet.class || entry.getClass() != NextTickListEntry.class)
            return queue.remove(entry);
        NextTickListEntry first = queue.pollFirst();
        if (opt$checkSchedule) {
            if (entry != first) throw new AssertionError("deadline order");
            if (++opt$removedTicks == 1000) System.out.println("AUDIT ordered deadlines=1000");
        }
        return true;
    }

    @Redirect(
            method = "tickPendingTicks",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/World;getBlockType(Lnet/minecraft/core/world/pos/TilePosc;)Lnet/minecraft/core/block/Block;"),
            allow = 1)
    private Block<?> opt$pendingBlock(World world, TilePosc pos) {
        if (world.getClass() == WorldClient.class
                && pos.getClass() == TilePos.class
                && (pos.y() & ~255) == 0
                && world.getChunkProvider() instanceof ChunkStreamer stream
                && stream.onGameThread()) {
            Chunk chunk = stream.peek(pos.x() >> 4, pos.z() >> 4);
            if (chunk != null && chunk.getClass() == Chunk.class) {
                ChunkSection section = chunk.getSection(pos.y() >> 4);
                if (section.getClass() == ChunkSection.class) {
                    short[] ids = section.blocks;
                    return Blocks.getBlock(BlockCells.id(ids, BlockCells.index(pos.x(), pos.y(), pos.z())));
                }
            }
        }
        return world.getBlockType(pos);
    }

    @Redirect(
            method = "scheduleBlockUpdate(Lnet/minecraft/core/world/pos/TilePosc;Lnet/minecraft/core/block/Block;J)V",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/World;areBlocksLoaded(Lnet/minecraft/core/world/pos/TilePosc;I)Z"),
            allow = 1)
    private boolean opt$range(World world, TilePosc pos, int radius) {
        if (radius != 8 || pos.getClass() != TilePos.class) return world.areBlocksLoaded(pos, radius);
        return opt$deadlineLoaded(world, pos.x() - 8, pos.y() - 8, pos.z() - 8, pos.x() + 8, pos.y() + 8, pos.z() + 8);
    }

    @Redirect(
            method = {
                "scheduleBlockUpdate(Lnet/minecraft/core/world/pos/TilePosc;Lnet/minecraft/core/block/Block;J)V",
                "tickPendingTicks"
            },
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/World;areBlocksLoaded(IIIIII)Z"),
            require = 2,
            allow = 2)
    private boolean opt$deadlineLoaded(World world, int x, int y, int z, int maxX, int maxY, int maxZ) {
        if (world.getClass() == WorldClient.class
                && (maxX >> 4) - (x >> 4) == 1
                && (maxZ >> 4) - (z >> 4) == 1
                && world.getChunkProvider() instanceof LoadedChunkLookup provider)
            return provider.btaopt$loaded(x >> 4, z >> 4, maxX >> 4, maxZ >> 4);
        return world.areBlocksLoaded(x, y, z, maxX, maxY, maxZ);
    }
}
