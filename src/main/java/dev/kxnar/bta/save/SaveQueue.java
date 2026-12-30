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

/**
 * The queue of chunks that BTA's save thread has to write. BTA has a linked list and searches all of it whenever a chunk is
 * added or somebody asks whether a chunk exists.
 *
 * <p>Hold the lock of the save thread to use it, except for {@link #mentions} and {@link #hasAny}.
 */
public final class SaveQueue<E> extends AbstractQueue<E> {
    /** An index does not pay off for a short queue, and takes too long to make for a very long one. */
    private static final int MIN_INDEXED = 16, MAX_INDEXED = 4096;

    private final Deque<E> entries = new ArrayDeque<>();
    private final Class<?> entryType;
    /** How often each entry is in the queue. */
    private final IdentityHashMap<E, Integer> counts = new IdentityHashMap<>();

    /** How many chunks at each place are in the queue or being written, whatever their world. */
    private final ConcurrentHashMap<Long, Integer> places = new ConcurrentHashMap<>();
    /** The place of the chunk that was taken last. */
    private Long writing;

    /** The chunks of one world by their place. Only made when {@link #pending} is called twice between changes. */
    private Long2ObjectOpenHashMap<Chunk> index;

    private World indexedWorld;
    private boolean wasAsked;

    /** @param entryType has to compare objects by identity. This makes {@link #contains} fast for them. */
    public SaveQueue(Class<?> entryType) {
        this.entryType = entryType;
    }

    private static long place(int x, int z) {
        return (long) x << 32 | z & 0xffffffffL;
    }

    /** Whether any column of any world may still be in the queue or being written. Needs no lock. */
    public boolean hasAny() {
        return !places.isEmpty();
    }

    /**
     * Whether a chunk at this place, of whatever world, may be in the queue or being written. If this returns false, there
     * is none. Needs no lock. That matters because the save thread keeps its lock while it writes a chunk.
     */
    public boolean mentions(int x, int z) {
        return !places.isEmpty() && places.containsKey(place(x, z));
    }

    /** To be called with the lock. The save thread does not give it back before the last chunk is written. */
    private void lastIsWritten() {
        if (writing == null) return;
        places.computeIfPresent(writing, (place, count) -> count == 1 ? null : count - 1);
        writing = null;
    }

    private void dropIndex() {
        index = null;
        indexedWorld = null;
        wasAsked = false;
    }

    @Override
    public int size() {
        lastIsWritten();
        return entries.size();
    }

    @Override
    public E peek() {
        return entries.peek();
    }

    @Override
    public Iterator<E> iterator() {
        return Collections.unmodifiableCollection(entries).iterator();
    }

    @Override
    public boolean contains(Object value) {
        if (value != null && value.getClass() == entryType) return counts.containsKey(value);
        return entries.contains(value);
    }

    @Override
    public boolean offer(E value) {
        dropIndex();
        if (value instanceof Chunk chunk) places.merge(place(chunk.pos.x, chunk.pos.z), 1, Integer::sum);
        entries.add(value);
        counts.merge(value, 1, Integer::sum);
        return true;
    }

    @Override
    public E poll() {
        dropIndex();
        lastIsWritten();
        E entry = entries.poll();
        if (entry instanceof Chunk chunk) writing = place(chunk.pos.x, chunk.pos.z);
        if (entry != null) counts.compute(entry, (key, count) -> count == 1 ? null : count - 1);
        return entry;
    }

    /**
     * Whether a chunk at this place is in the queue for this world.
     *
     * @param worlds the queue beside this one, with the world that each chunk was queued for
     */
    public boolean pending(Queue<World> worlds, World world, int x, int z) {
        if (entries.isEmpty()) return false;
        if (index != null && indexedWorld == world) {
            // If it is not in the index, search anyway: the position of a chunk can change while it is in the queue.
            Chunk hit = index.get(place(x, z));
            if (hit != null && hit.pos.x == x && hit.pos.z == z) return true;
        }
        boolean shouldBuildIndex =
                index == null && wasAsked && entries.size() >= MIN_INDEXED && entries.size() <= MAX_INDEXED;
        wasAsked = true;
        if (shouldBuildIndex) {
            index = new Long2ObjectOpenHashMap<>(entries.size());
            indexedWorld = world;
        }
        boolean found = false;
        Iterator<World> worldOf = worlds.iterator();
        for (E entry : entries) {
            if (!worldOf.hasNext()) break;
            if (worldOf.next() != world) continue;
            Chunk chunk = (Chunk) entry;
            if (shouldBuildIndex) index.put(place(chunk.pos.x, chunk.pos.z), chunk);
            if (chunk.pos.x == x && chunk.pos.z == z) {
                if (!shouldBuildIndex) return true;
                found = true;
            }
        }
        return found;
    }
}
