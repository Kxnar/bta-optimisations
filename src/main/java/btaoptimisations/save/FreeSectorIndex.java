package btaoptimisations.save;

import java.util.ArrayList;
import java.util.BitSet;

/**
 * The sectors of a region file, with true for those that are free. BTA looks for the first free one for every chunk that it
 * writes, and a bit set finds it much faster than a list. Only works as long as BTA only adds and sets sectors.
 */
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
