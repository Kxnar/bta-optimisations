package dev.kxnar.bta.entity;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.Arrays;
import java.util.Objects;

/**
 * A list for BTA's {@code ParticleEngine}, which goes through all particles in each tick and removes the dead ones as it
 * goes. An ordinary list moves everything behind a removed entry forward each time.
 *
 * <p>This one leaves a gap in the array where the last entry was removed. The next removal only moves the entries
 * between the two, so in one pass each of them moves once at most. {@link #compact} closes the gap.
 *
 * <p>Only the methods that the {@code ParticleEngine} calls know about the gap.
 */
public final class ParticleList<T> extends ObjectArrayList<T> {
    /** Where the gap is and how long, if there is one. The entry with the index gapStart comes after it. */
    private int gapStart, gap;

    @Override
    public T get(int index) {
        Objects.checkIndex(index, size);
        return a[index < gapStart ? index : index + gap];
    }

    @Override
    public T remove(int index) {
        Objects.checkIndex(index, size);
        if (index < gapStart) compact();
        if (gap != 0 && index != gapStart) System.arraycopy(a, gapStart + gap, a, gapStart, index - gapStart);
        T old = a[index + gap];
        a[index + gap] = null;
        gapStart = index;
        gap++;
        size--;
        return old;
    }

    public void compact() {
        if (gap == 0) return;
        System.arraycopy(a, gapStart + gap, a, gapStart, size - gapStart);
        Arrays.fill(a, size, size + gap, null);
        gapStart = gap = 0;
    }

    @Override
    public boolean add(T item) {
        compact();
        return super.add(item);
    }

    @Override
    public void clear() {
        Arrays.fill(a, 0, size + gap, null);
        gapStart = gap = size = 0;
    }
}
