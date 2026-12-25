package btaoptimisations.mesh;

import java.util.AbstractList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The entries of a RenderList. BTA removes entries from the middle all the time, which takes a search through thousands
 * of them in an ordinary list. An entry must not be added twice.
 */
public final class DrawEntries<E> extends AbstractList<E> {
    private final Set<E> entries = new LinkedHashSet<>();

    @Override
    public boolean add(E entry) {
        if (!entries.add(entry)) throw new IllegalArgumentException("Already in the list: " + entry);
        modCount++;
        return true;
    }

    @Override
    public boolean remove(Object entry) {
        if (!entries.remove(entry)) return false;
        modCount++;
        return true;
    }

    @Override
    public int size() {
        return entries.size();
    }

    @Override
    public Iterator<E> iterator() {
        return entries.iterator();
    }

    /** Slow, but BTA never asks. */
    @Override
    public E get(int index) {
        var all = entries.iterator();
        for (int i = 0; i < index; i++) all.next();
        return all.next();
    }
}
