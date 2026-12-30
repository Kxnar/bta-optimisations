package dev.kxnar.bta.worldgen;

import java.util.Arrays;

/**
 * Columns ordered by a score, lowest first: an in-place binary min-heap with lazy O(N) re-heapification after the
 * {@link LoadArea} changes.
 *
 * <p>While {@link #isDirty} is true, additions and removals take O(1) without maintaining heap order. The next
 * {@link #ensureOrdered} recomputes every score and restores the heap bottom-up in O(N) without allocations.
 *
 * <p>Not safe for several threads. Guarded by the lock of {@link ChunkPipeline}.
 */
final class ColumnHeap {
    private final byte kind;
    private Column[] heap = new Column[256];
    private int size;
    private boolean dirty;

    ColumnHeap(byte kind) {
        this.kind = kind;
    }

    int size() {
        return size;
    }

    boolean isEmpty() {
        return size == 0;
    }

    boolean isDirty() {
        return dirty;
    }

    void markDirty() {
        dirty = true;
    }

    /** Recomputes scores for a fixed ring and restores heap order in O(N) if {@link #markDirty} was called. */
    void ensureOrdered(LoadArea area, int ring) {
        if (!dirty) return;
        dirty = false;
        for (int i = 0; i < size; i++) {
            Column column = heap[i];
            column.heapScore = area.score(column.x, column.z, ring);
        }
        for (int i = (size >>> 1) - 1; i >= 0; i--) moveDown(i, heap[i]);
    }

    /** Adds the column without maintaining heap order. Only call when {@link #isDirty} is true. */
    void addUnordered(Column column) {
        if (column.heapKind == kind) return;
        ensureCapacity(size + 1);
        column.heapKind = kind;
        put(size++, column);
    }

    /** Inserts or updates the column with this score. While dirty, only ensures membership in O(1). */
    void addOrUpdate(Column column, long score) {
        if (dirty) {
            addUnordered(column);
            return;
        }
        if (column.heapKind == kind) {
            long before = column.heapScore;
            if (before == score) return;
            column.heapScore = score;
            if (score < before) moveUp(column.heapIndex, column);
            else moveDown(column.heapIndex, column);
            return;
        }
        ensureCapacity(size + 1);
        column.heapKind = kind;
        column.heapScore = score;
        moveUp(size++, column);
    }

    /** Removes the column if present. O(1) while dirty, O(log N) while ordered. */
    boolean remove(Column column) {
        if (column.heapKind != kind) return false;
        int index = column.heapIndex;
        column.heapKind = Column.NO_HEAP;
        column.heapIndex = -1;
        Column last = heap[--size];
        heap[size] = null;
        if (index == size) return true;
        if (dirty) {
            put(index, last);
        } else if (last.heapScore < column.heapScore) {
            moveUp(index, last);
        } else {
            moveDown(index, last);
        }
        return true;
    }

    /** The lowest-score column. Caller must have called {@link #ensureOrdered} and checked {@link #isEmpty}. */
    Column peek() {
        return heap[0];
    }

    /** Removes and returns the lowest-score column. Must be ordered and non-empty. */
    Column poll() {
        Column first = heap[0];
        first.heapKind = Column.NO_HEAP;
        first.heapIndex = -1;
        Column last = heap[--size];
        heap[size] = null;
        if (size > 0) moveDown(0, last);
        return first;
    }

    void clear() {
        for (int i = 0; i < size; i++) {
            heap[i].heapKind = Column.NO_HEAP;
            heap[i].heapIndex = -1;
            heap[i] = null;
        }
        size = 0;
        dirty = false;
    }

    private void ensureCapacity(int needed) {
        if (needed <= heap.length) return;
        int capacity = heap.length;
        while (capacity < needed) capacity <<= 1;
        heap = Arrays.copyOf(heap, capacity);
    }

    private void moveUp(int index, Column column) {
        long score = column.heapScore;
        while (index > 0) {
            int parentIndex = (index - 1) >>> 1;
            Column parent = heap[parentIndex];
            if (parent.heapScore <= score) break;
            put(index, parent);
            index = parentIndex;
        }
        put(index, column);
    }

    private void moveDown(int index, Column column) {
        long score = column.heapScore;
        int firstLeaf = size >>> 1;
        while (index < firstLeaf) {
            int childIndex = (index << 1) + 1;
            int right = childIndex + 1;
            if (right < size && heap[right].heapScore < heap[childIndex].heapScore) childIndex = right;
            Column child = heap[childIndex];
            if (score <= child.heapScore) break;
            put(index, child);
            index = childIndex;
        }
        put(index, column);
    }

    private void put(int index, Column column) {
        heap[index] = column;
        column.heapIndex = index;
    }
}
