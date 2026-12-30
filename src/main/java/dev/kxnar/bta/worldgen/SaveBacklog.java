package dev.kxnar.bta.worldgen;

import dev.kxnar.bta.save.SaveThread;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayDeque;
import java.util.Collection;
import net.minecraft.core.world.chunk.Chunk;

/** Columns that wait to be saved or are being saved. Hold the lock of the {@link ChunkPipeline} to use it. */
final class SaveBacklog {
    /** With more columns than this, saving no longer waits until there is nothing else to do. */
    private static final int TOO_MANY = 512;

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

    /** Returns the next one to save, or null. Call {@link #written} after that. */
    Chunk poll() {
        return queue.poll();
    }

    /**
     * Returns this column if it is not saved yet, or else null. The caller has to save it then and call {@link #written},
     * even if somebody else is saving it already.
     */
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

    boolean isTooLong() {
        return queue.size() > TOO_MANY;
    }

    int size() {
        return queue.size();
    }

    /** Whether this column is completely saved. Its blocks may not change before that. */
    boolean isSaved(int x, int z) {
        return (unsaved.isEmpty() || !unsaved.containsKey(ColumnGraph.key(x, z))) && !SaveThread.mayHaveToWrite(x, z);
    }

    boolean isSaved(Column[] columns) {
        if (unsaved.isEmpty() && !SaveThread.mayHaveAnyToWrite()) return true;
        for (Column column : columns) if (!isSaved(column.x, column.z)) return false;
        return true;
    }
}
