package dev.kxnar.bta.mesh;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongRBTreeSet;

/** Best-fit allocator for the shared vertex buffer. Neighbouring gaps are merged when freed. */
public final class BufferSpaceAllocator {
    private final Long2LongOpenHashMap starts = new Long2LongOpenHashMap(), ends = new Long2LongOpenHashMap();
    // Gap size in the high half and its start, in units, in the low half.
    private final LongRBTreeSet sizes = new LongRBTreeSet();
    private final int unit;
    private long top, used;

    public BufferSpaceAllocator(int unit) {
        this.unit = unit;
        starts.defaultReturnValue(-1);
        ends.defaultReturnValue(-1);
    }

    private long order(long at, long size) {
        return size / unit << 32 | at / unit;
    }

    private void link(long at, long size) {
        starts.put(at, size);
        ends.put(at + size, at);
        sizes.add(order(at, size));
    }

    private void unlink(long at, long size) {
        starts.remove(at);
        ends.remove(at + size);
        sizes.remove(order(at, size));
    }

    /** End of the highest allocation. */
    public long top() {
        return top;
    }

    public long used() {
        return used;
    }

    /** O(1) reset when all live allocations are gone. */
    public void clear() {
        starts.clear();
        ends.clear();
        sizes.clear();
        top = used = 0;
    }

    public long take(long size) {
        if (size <= 0 || size % unit != 0) throw new IllegalArgumentException("size " + size);
        used += size;
        var fit = sizes.iterator(order(0, size) - 1);
        if (!fit.hasNext()) {
            long at = top;
            top += size;
            return at;
        }
        long key = fit.nextLong(), at = (key & 0xffffffffL) * unit, gap = (key >>> 32) * unit;
        unlink(at, gap);
        if (gap > size) link(at + size, gap - size);
        return at;
    }

    public void free(long at, long size) {
        used -= size;
        long before = ends.get(at);
        if (before >= 0) {
            unlink(before, at - before);
            size += at - before;
            at = before;
        }
        long after = starts.get(at + size);
        if (after >= 0) {
            unlink(at + size, after);
            size += after;
        }
        if (at + size == top) top = at;
        else link(at, size);
    }
}
