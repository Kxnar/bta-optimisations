package dev.kxnar.bta.worldgen;

import dev.kxnar.bta.save.ChunkSaveBatch;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayDeque;
import java.util.Collection;
import net.minecraft.core.world.chunk.Chunk;

/** Columns that wait to be saved or are being saved. The lock of the {@link ChunkPipeline} guards all of it. */
final class SaveBacklog {
    /** With more than this, saving no longer waits until there is nothing else to do. */
    private static final int MANY = 512;

    private final ArrayDeque<Chunk> queue = new ArrayDeque<>();
    /** Everything in the queue, and what has been taken from it but not {@link #written} yet. */
    private final Long2ObjectOpenHashMap<Chunk> unsaved = new Long2ObjectOpenHashMap<>();

    void add(Chunk chunk) {
        chunk.isModified = false;
        unsaved.put(ColumnGraph.key(chunk.pos.x, chunk.pos.z), chunk);
        queue.add(chunk);
    }

    void addUnlessWaiting(Chunk chunk) {
        if (!unsaved.containsKey(ColumnGraph.key(chunk.pos.x, chunk.pos.z))) add(chunk);
    }

    /** The next one to write, or null. */
    Chunk poll() {
        return queue.poll();
    }

    /** If this column still has to be written, takes it out of the queue so that the caller does it. */
    Chunk claim(int x, int z) {
        Chunk chunk = unsaved.get(ColumnGraph.key(x, z));
        if (chunk != null) queue.remove(chunk);
        return chunk;
    }

    void drainTo(Collection<Chunk> target) {
        target.addAll(queue);
        queue.clear();
    }

    void written(Chunk chunk) {
        unsaved.remove(ColumnGraph.key(chunk.pos.x, chunk.pos.z), chunk);
    }

    boolean tooLong() {
        return queue.size() > MANY;
    }

    int size() {
        return queue.size();
    }

    /** Whether nobody reads this column to save it. Until then its blocks may not change. */
    boolean isSaved(int x, int z) {
        return !unsaved.containsKey(ColumnGraph.key(x, z)) && !ChunkSaveBatch.mentions(x, z);
    }

    boolean isSaved(Column[] columns) {
        for (Column column : columns) if (!isSaved(column.x, column.z)) return false;
        return true;
    }
}
