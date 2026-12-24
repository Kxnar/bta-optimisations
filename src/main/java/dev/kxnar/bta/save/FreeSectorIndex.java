package dev.kxnar.bta.save;

import java.util.ArrayList;
import java.util.BitSet;

/** RegionFile appends and assigns sectors, never removes them. Keep Java's run selection. */
public final class FreeSectorIndex extends ArrayList<Boolean> {
    private final BitSet free;

    public FreeSectorIndex(int capacity) {
        super(capacity);
        free = new BitSet(capacity);
    }

    @Override
    public boolean add(Boolean value) {
        boolean added = super.add(value);
        free.set(size() - 1, Boolean.TRUE.equals(value));
        return added;
    }

    @Override
    public Boolean set(int index, Boolean value) {
        Boolean old = super.set(index, value);
        free.set(index, Boolean.TRUE.equals(value));
        return old;
    }

    @Override
    public int indexOf(Object value) {
        return value == Boolean.TRUE ? free.nextSetBit(0) : super.indexOf(value);
    }
}
