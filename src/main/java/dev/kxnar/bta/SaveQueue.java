package dev.kxnar.bta;

import java.util.*;

/** BTA's three private FIFOs are mutated together under its existing lock. */
public final class SaveQueue<E> extends AbstractQueue<E> {
    private final Deque<E> entries = new ArrayDeque<>();
    private final IdentityHashMap<E, Integer> counts = new IdentityHashMap<>();
    private final Class<?> exactType;

    public SaveQueue(Class<?> exactType) { this.exactType = exactType; }

    public int size() { return entries.size(); }
    public E peek() { return entries.peek(); }
    public Iterator<E> iterator() { return Collections.unmodifiableCollection(entries).iterator(); }

    public boolean contains(Object value) {
        if (value != null && value.getClass() == exactType) return counts.containsKey(value);
        return entries.contains(value);
    }

    public boolean offer(E value) {
        entries.add(value);
        counts.merge(value, 1, Integer::sum);
        return true;
    }

    public E poll() {
        E entry = entries.poll();
        if (entry != null) counts.compute(entry, (k, count) -> count == 1 ? null : count - 1);
        return entry;
    }
}
