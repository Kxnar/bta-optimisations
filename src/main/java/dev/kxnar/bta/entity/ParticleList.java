package dev.kxnar.bta.entity;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.Arrays;
import java.util.Objects;

/**
 * Only the two private ParticleEngine arrays use this list. During a tick, the live prefix
 * and suffix are separated by the removed entries. Moving forward copies each survivor
 * at most once. The six list operations used by the pinned engine see changes immediately,
 * even when a particle creates another particle or evicts an earlier one at the cap.
 */
public final class ParticleList<T> extends ObjectArrayList<T> {
    private int split, gap;

    @Override
    public T get(int index) {
        Objects.checkIndex(index, size);
        return a[index < split ? index : index + gap];
    }

    @Override
    public T remove(int index) {
        Objects.checkIndex(index, size);
        if (index < split) compact();
        if (gap != 0 && index != split) System.arraycopy(a, split + gap, a, split, index - split);
        T old = a[index + gap];
        a[index + gap] = null;
        split = index;
        gap++;
        size--;
        return old;
    }

    public void compact() {
        if (gap == 0) return;
        System.arraycopy(a, split + gap, a, split, size - split);
        Arrays.fill(a, size, size + gap, null);
        split = gap = 0;
    }

    @Override
    public boolean add(T item) {
        compact();
        return super.add(item);
    }

    @Override
    public void clear() {
        Arrays.fill(a, 0, size + gap, null);
        split = gap = size = 0;
    }
}
