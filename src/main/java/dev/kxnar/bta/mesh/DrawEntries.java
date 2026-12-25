package dev.kxnar.bta.mesh;

import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import java.util.AbstractList;
import java.util.ArrayList;

/** RenderList checks emptiness, appends new VBO entries and removes by identity.
 * The separate visible set and the order passed to glMultiDrawArrays stay untouched. */
public final class DrawEntries<E> extends AbstractList<E> {
    private ObjectLinkedOpenHashSet<E> entries = new ObjectLinkedOpenHashSet<>();
    private ArrayList<E> ordinary;
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private final ArrayList<E> expected = AUDIT ? new ArrayList<>() : null;
    private int removals;

    private ArrayList<E> list() {
        if (ordinary == null) {
            ordinary = new ArrayList<>(entries);
            entries = null;
        }
        return ordinary;
    }

    public int size() {
        return ordinary == null ? entries.size() : ordinary.size();
    }

    // An indexed access, duplicate entry or external mutation needs all List semantics.
    public E get(int index) {
        return list().get(index);
    }

    public E set(int index, E value) {
        return list().set(index, value);
    }

    public void add(int index, E value) {
        list().add(index, value);
        modCount++;
    }

    public E remove(int index) {
        E old = list().remove(index);
        modCount++;
        return old;
    }

    public boolean add(E value) {
        if (ordinary != null || !entries.add(value)) list().add(value);
        if (AUDIT && ordinary == null) expected.add(value);
        modCount++;
        return true;
    }

    public boolean remove(Object value) {
        boolean removed = ordinary == null ? entries.remove(value) : ordinary.remove(value);
        if (AUDIT && ordinary == null) {
            if (removed != expected.remove(value) || entries.size() != expected.size())
                throw new AssertionError("draw list membership");
            int i = 0;
            for (E entry : entries) if (entry != expected.get(i++)) throw new AssertionError("draw list order");
            if (++removals == 8) System.out.println("AUDIT indexed draw removals=8");
        }
        if (removed) modCount++;
        return removed;
    }
}
