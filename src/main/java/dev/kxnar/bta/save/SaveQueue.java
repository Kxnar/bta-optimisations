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
 * The queue of chunks that BTA's save thread has to write. BTA uses a linked list, and searches all of it
 * whenever a chunk is added, and whenever somebody asks whether a chunk exists.
 *
 * <p>Everything except {@link #mentions} is for whoever holds the lock of the save thread.
 */
public final class SaveQueue<E> extends AbstractQueue<E> {
    private final Deque<E> entries = new ArrayDeque<>();
    private final Class<?> entryType;
    /** How often each entry is in the queue. */
    private final IdentityHashMap<E, Integer> counts = new IdentityHashMap<>();

    /** How many chunks at each place are in the queue or being written, whatever their world. */
    private final ConcurrentHashMap<Long, Integer> places = new ConcurrentHashMap<>();
    /** The place of the chunk that was taken last. */
    private Long writing;

    /**
     * The chunks of one world by their place, built when somebody asks for the second time since the queue
     * last changed. Null before.
     */
    private Long2ObjectOpenHashMap<Chunk> index;

    private World indexedWorld;
    private boolean asked;

    /** For any type but this one, {@link #contains} compares as Java does. */
    public SaveQueue(Class<?> entryType) {
        this.entryType = entryType;
    }

    private static long place(int x, int z) {
        return (long) x << 32 | z & 0xffffffffL;
    }

    /**
     * Whether a chunk at this place may be waiting or being written. If not, there is none. Needs no lock,
     * which the save thread has for as long as it writes a chunk.
     */
    public boolean mentions(int x, int z) {
        return places.containsKey(place(x, z));
    }

    /** Whoever has the lock knows that the chunk that was taken last is written. */
    private void lastIsWritten() {
        if (writing == null) return;
        places.computeIfPresent(writing, (place, count) -> count == 1 ? null : count - 1);
        writing = null;
    }

    private void dropIndex() {
        index = null;
        indexedWorld = null;
        asked = false;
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
            // The position of a chunk can change while it waits, so a miss does not mean anything.
            Chunk hit = index.get(place(x, z));
            if (hit != null && hit.pos.x == x && hit.pos.z == z) return true;
        }
        boolean build = index == null && asked && entries.size() >= 16 && entries.size() <= 4096;
        asked = true;
        if (build) {
            index = new Long2ObjectOpenHashMap<>(entries.size());
            indexedWorld = world;
        }
        boolean found = false;
        Iterator<World> worldOf = worlds.iterator();
        for (E entry : entries) {
            if (!worldOf.hasNext()) break;
            if (worldOf.next() != world) continue;
            Chunk chunk = (Chunk) entry;
            if (build) index.put(place(chunk.pos.x, chunk.pos.z), chunk);
            if (chunk.pos.x == x && chunk.pos.z == z) {
                if (!build) return true;
                found = true;
            }
        }
        return found;
    }
}
