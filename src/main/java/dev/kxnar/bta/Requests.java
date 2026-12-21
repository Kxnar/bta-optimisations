package dev.kxnar.bta;

import java.util.ArrayList;
import java.util.function.Predicate;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.core.world.pos.ChunkPos;

/** The generator locks this list, enqueues owned copies, prunes, then removes index zero. */
public final class Requests extends ArrayList<ChunkPos> {
    private final Long2IntOpenHashMap keys = new Long2IntOpenHashMap();

    private long additions;

    // The generator holds its queue lock. Never acquire the loaded map from
    // that lock or write the game thread's two-field last-query cache.
    public static final class Residents {
        private final it.unimi.dsi.fastutil.longs.LongOpenHashSet loaded=
                new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        private Requests last;
        private long seen;
        private boolean changed;
        private final Predicate<ChunkPos> contains=p->loaded.contains(key(p));

        public synchronized void add(ChunkPos p) { changed|=loaded.add(key(p)); }
        public synchronized void remove(int x,int z) { loaded.remove(((long)x<<32)|(z&0xffffffffL)); }
        public synchronized void clear() { loaded.clear(); last=null; changed=false; }

        public synchronized boolean prune(Requests queue) {
            if (queue==last && queue.additions==seen && !changed) return false;
            boolean result=queue.removeIf(contains);
            last=queue;
            seen=queue.additions;
            changed=false;
            return result;
        }
    }

    private static long key(ChunkPos pos) {
        return ((long)pos.x << 32) | (pos.z & 0xffffffffL);
    }

    @Override public void clear() {
        super.clear();
        keys.clear();
    }

    @Override public boolean contains(Object pos) {
        return pos instanceof ChunkPos p ? keys.containsKey(key(p)) : super.contains(pos);
    }

    @Override public boolean add(ChunkPos pos) {
        additions++;
        keys.addTo(key(pos), 1);
        return super.add(pos);
    }

    @Override public ChunkPos remove(int i) {
        ChunkPos p = super.remove(i);
        if (keys.addTo(key(p), -1) == 1) keys.remove(key(p));
        return p;
    }

    @Override public boolean removeIf(Predicate<? super ChunkPos> test) {
        // ArrayList commits only after evaluating all predicates. Keep the index unchanged on throw.
        if (!super.removeIf(test)) return false;
        keys.clear();
        for (int i = 0; i < size(); i++) keys.addTo(key(get(i)), 1);
        return true;
    }
}
