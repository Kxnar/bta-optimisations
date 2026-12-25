package dev.kxnar.bta.save;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.AbstractQueue;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;

/** BTA's three private FIFOs are mutated together under its existing lock. */
public final class SaveQueue<E> extends AbstractQueue<E> {
    private final Deque<E> entries = new ArrayDeque<>();
    private final IdentityHashMap<E, Integer> counts = new IdentityHashMap<>();
    private final Class<?> exactType;

    public SaveQueue(Class<?> exactType) {
        this.exactType = exactType;
    }

    // Coordinates of every queued chunk and of the one being written, whatever its
    // world. Readable without the lock, which BTA holds for the length of a write.
    private final ConcurrentHashMap<Long, Integer> places = new ConcurrentHashMap<>();
    private Long writing;

    /** False only if no chunk at these coordinates is waiting or being written. */
    public boolean mentions(int x, int z) {
        return places.containsKey(key(x, z));
    }

    /** Every caller holds the lock, so the last write has returned. */
    private void written() {
        if (writing == null) return;
        places.computeIfPresent(writing, (k, n) -> n == 1 ? null : n - 1);
        writing = null;
    }

    public int size() {
        written();
        return entries.size();
    }

    public E peek() {
        return entries.peek();
    }

    public Iterator<E> iterator() {
        return Collections.unmodifiableCollection(entries).iterator();
    }

    public boolean contains(Object value) {
        if (value != null && value.getClass() == exactType) return counts.containsKey(value);
        return entries.contains(value);
    }

    public boolean offer(E value) {
        changed();
        if (value instanceof Chunk chunk) places.merge(key(chunk.pos.x, chunk.pos.z), 1, Integer::sum);
        entries.add(value);
        counts.merge(value, 1, Integer::sum);
        return true;
    }

    public E poll() {
        changed();
        written();
        E entry = entries.poll();
        if (entry instanceof Chunk chunk) writing = key(chunk.pos.x, chunk.pos.z);
        if (entry != null) counts.compute(entry, (k, count) -> count == 1 ? null : count - 1);
        return entry;
    }

    // The coordinate cache is a positive hint only. A mutable ChunkPos can
    // change while a chunk is queued. Check the actual object before a hit
    // and search in FIFO order on every miss. Never substitute the chunk's
    // world field for the world actually enqueued with it.
    private Long2ObjectOpenHashMap<Chunk> positions;
    private World indexedWorld;
    private boolean queried;
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private static int hits;

    private void changed() {
        positions = null;
        indexedWorld = null;
        queried = false;
    }

    private static long key(int x, int z) {
        return (long) x << 32 | z & 0xffffffffL;
    }

    public boolean pending(Queue<World> worlds, World world, int x, int z) {
        if (entries.isEmpty()) return false;
        if (positions != null && indexedWorld == world) {
            Chunk hint = positions.get(key(x, z));
            if (hint != null && hint.pos.x == x && hint.pos.z == z) {
                if (AUDIT && ++hits == 64) System.out.println("AUDIT pending slot hits=64");
                return true;
            }
        }
        boolean build = positions == null && queried && entries.size() >= 16 && entries.size() <= 4096;
        queried = true;
        if (build) {
            positions = new Long2ObjectOpenHashMap<>(entries.size());
            indexedWorld = world;
        }
        boolean match = false;
        Iterator<World> paired = worlds.iterator();
        for (E queued : entries) {
            if (!paired.hasNext()) break;
            if (paired.next() != world) continue;
            Chunk chunk = (Chunk) queued;
            if (build) positions.put(key(chunk.pos.x, chunk.pos.z), chunk);
            if (chunk.pos.x == x && chunk.pos.z == z) {
                if (!build) return true;
                match = true;
            }
        }
        return match;
    }
}
