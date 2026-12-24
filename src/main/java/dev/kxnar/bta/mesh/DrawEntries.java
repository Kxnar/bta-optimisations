package dev.kxnar.bta.mesh;

import java.util.AbstractList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The entries of a RenderList. BTA only adds entries, removes them and asks how many there are. In an ordinary list it
 * has to search for an entry to remove it, and there are thousands. No entry can be in the list twice.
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
