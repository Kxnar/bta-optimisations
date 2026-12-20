package dev.kxnar.bta;

import java.util.ArrayList;
import java.util.function.Predicate;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.core.world.pos.ChunkPos;

/** The generator locks this list, enqueues owned copies, prunes, then removes index zero. */
public final class Requests extends ArrayList<ChunkPos> {
    private final Long2IntOpenHashMap keys = new Long2IntOpenHashMap();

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
