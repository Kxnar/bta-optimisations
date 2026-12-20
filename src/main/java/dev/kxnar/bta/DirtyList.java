package dev.kxnar.bta;

import java.util.*;
import net.minecraft.client.render.terrain.*;

/** Ordered list with an identity index. Custom renderers retain their equals semantics. */
public final class DirtyList extends AbstractList<ChunkRenderer> implements RandomAccess {
    private final ArrayList<ChunkRenderer> ordered = new ArrayList<>();
    private final IdentityHashMap<ChunkRenderer, Integer> counts = new IdentityHashMap<>();

    public int size() { return ordered.size(); }
    public ChunkRenderer get(int i) { return ordered.get(i); }

    public boolean contains(Object value) {
        if (value != null && value.getClass() == ChunkRendererMultiDraw.class)
            return counts.containsKey(value);
        return ordered.contains(value);
    }

    public void add(int i, ChunkRenderer value) {
        ordered.add(i, value);
        counts.merge(value, 1, Integer::sum);
        modCount++;
    }

    public ChunkRenderer remove(int i) {
        ChunkRenderer old = ordered.remove(i);
        forget(old);
        modCount++;
        return old;
    }

    public boolean remove(Object value) {
        int index = ordered.indexOf(value);
        if (index < 0) return false;
        remove(index);
        return true;
    }

    public ChunkRenderer set(int i, ChunkRenderer value) {
        ChunkRenderer old = ordered.set(i, value);
        forget(old);
        counts.merge(value, 1, Integer::sum);
        return old;
    }

    private void forget(ChunkRenderer value) {
        counts.compute(value, (k, count) -> count == 1 ? null : count - 1);
    }

    public void clear() {
        ordered.clear();
        counts.clear();
        modCount++;
    }
}
