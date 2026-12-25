package btaoptimisations.mesh;

import java.util.Arrays;
import java.util.function.ToDoubleFunction;

/**
 * Mesh jobs, nearest first: a <a href="https://en.wikipedia.org/wiki/Binary_heap">binary heap</a>. Unlike
 * {@link java.util.PriorityQueue} it can remove any job without searching, because each job knows its index. The entries
 * below index i are at 2i + 1 and 2i + 2.
 *
 * <p>Not safe for several threads. {@link MeshJobs} guards it with its lock.
 */
final class MeshJobQueue {
    private MeshJob[] heap = new MeshJob[256];
    private int size;

    int size() {
        return size;
    }

    boolean isEmpty() {
        return size == 0;
    }

    void add(MeshJob job) {
        if (size == heap.length) heap = Arrays.copyOf(heap, heap.length * 2);
        moveUp(size++, job);
    }

    /** Removes the nearest job. The queue must not be empty. */
    MeshJob takeNearest() {
        MeshJob nearest = heap[0];
        nearest.queueIndex = -1;
        MeshJob last = removeLast();
        if (size > 0) moveDown(0, last);
        return nearest;
    }

    /** @return false if the job is not in here */
    boolean remove(MeshJob job) {
        int index = job.queueIndex;
        if (index < 0) return false;
        job.queueIndex = -1;
        MeshJob last = removeLast();
        if (index == size) return true;
        if (last.distance < job.distance) moveUp(index, last);
        else moveDown(index, last);
        return true;
    }

    /** Sorts again after the viewpoint has moved. */
    void updateDistances(ToDoubleFunction<MeshJob> distance) {
        for (int i = 0; i < size; i++) heap[i].distance = distance.applyAsDouble(heap[i]);
        for (int i = (size >>> 1) - 1; i >= 0; i--) moveDown(i, heap[i]);
    }

    void cancelAll() {
        for (int i = 0; i < size; i++) {
            heap[i].isCancelled = true;
            heap[i].queueIndex = -1;
            heap[i] = null;
        }
        size = 0;
    }

    private MeshJob removeLast() {
        MeshJob last = heap[--size];
        heap[size] = null;
        return last;
    }

    /** Puts the job at this index or, as long as it is nearer than the one above, higher up. */
    private void moveUp(int index, MeshJob job) {
        while (index > 0) {
            int parentIndex = (index - 1) >>> 1;
            MeshJob parent = heap[parentIndex];
            if (parent.distance <= job.distance) break;
            put(index, parent);
            index = parentIndex;
        }
        put(index, job);
    }

    /** Puts the job at this index or, as long as it is further away than one below, lower down. */
    private void moveDown(int index, MeshJob job) {
        int firstLeaf = size >>> 1;
        while (index < firstLeaf) {
            int childIndex = (index << 1) + 1;
            int right = childIndex + 1;
            if (right < size && heap[right].distance < heap[childIndex].distance) childIndex = right;
            MeshJob child = heap[childIndex];
            if (job.distance <= child.distance) break;
            put(index, child);
            index = childIndex;
        }
        put(index, job);
    }

    private void put(int index, MeshJob job) {
        heap[index] = job;
        job.queueIndex = index;
    }
}
