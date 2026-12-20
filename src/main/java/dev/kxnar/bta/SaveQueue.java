package dev.kxnar.bta;

import java.util.*;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;

/** BTA's three private FIFOs are mutated together under its existing lock. */
public final class SaveQueue<E> extends AbstractQueue<E> {
    private final Deque<E> entries = new ArrayDeque<>();
    private final IdentityHashMap<E, Integer> counts = new IdentityHashMap<>();
    private final Class<?> exactType;

    public SaveQueue(Class<?> exactType) { this.exactType = exactType; }

    public int size() { return entries.size(); }
    public E peek() { return entries.peek(); }
    public Iterator<E> iterator() { return Collections.unmodifiableCollection(entries).iterator(); }

    public boolean contains(Object value) {
        if (value != null && value.getClass() == exactType) return counts.containsKey(value);
        return entries.contains(value);
    }

    public boolean offer(E value) {
        changed();
        entries.add(value);
        counts.merge(value, 1, Integer::sum);
        return true;
    }

    public E poll() {
        changed();
        E entry = entries.poll();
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
    private static final boolean AUDIT=Boolean.getBoolean("btaopt.audit");
    private static int hits;

    private void changed() {
        positions=null;
        indexedWorld=null;
        queried=false;
    }

    private static long key(int x,int z) { return (long)x<<32 | z&0xffffffffL; }

    public boolean pending(Queue<World> worlds,World world,int x,int z) {
        if (entries.isEmpty()) return false;
        if (positions!=null && indexedWorld==world) {
            Chunk hint=positions.get(key(x,z));
            if (hint!=null && hint.pos.x==x && hint.pos.z==z) {
                if (AUDIT && ++hits==64) System.out.println("AUDIT pending slot hits=64");
                return true;
            }
        }
        boolean build=positions==null && queried && entries.size()>=16 && entries.size()<=4096;
        queried=true;
        if (build) {
            positions=new Long2ObjectOpenHashMap<>(entries.size());
            indexedWorld=world;
        }
        boolean match=false;
        Iterator<World> paired=worlds.iterator();
        for (E queued : entries) {
            if (!paired.hasNext()) break;
            if (paired.next()!=world) continue;
            Chunk c=(Chunk)queued;
            if (build) positions.put(key(c.pos.x,c.pos.z),c);
            if (c.pos.x==x && c.pos.z==z) {
                if (!build) return true;
                match=true;
            }
        }
        return match;
    }
}
