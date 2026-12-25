package btaoptimisations.mesh;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongRBTreeSet;

/**
 * Hands out parts of a large buffer. It takes the smallest gap that fits, and merges neighbouring gaps when something is
 * freed. Addresses and sizes are in bytes and multiples of the unit.
 */
public final class BufferSpaceAllocator {
    /** From the start of each gap to its size, and from the end of each gap to its start. */
    private final Long2LongOpenHashMap sizesByStart = new Long2LongOpenHashMap(),
            startsByEnd = new Long2LongOpenHashMap();
    /**
     * All gaps, smallest first. Each is {@code size << 32 | start}, both in units, so sorting the longs sorts by size and
     * then by start.
     */
    private final LongRBTreeSet gapsBySize = new LongRBTreeSet();

    private final int unit;
    private long top, used;

    public BufferSpaceAllocator(int unit) {
        this.unit = unit;
        sizesByStart.defaultReturnValue(-1);
        startsByEnd.defaultReturnValue(-1);
    }

    private long sortKey(long start, long size) {
        return size / unit << 32 | start / unit;
    }

    private void addGap(long start, long size) {
        sizesByStart.put(start, size);
        startsByEnd.put(start + size, start);
        gapsBySize.add(sortKey(start, size));
    }

    private void removeGap(long start, long size) {
        sizesByStart.remove(start);
        startsByEnd.remove(start + size);
        gapsBySize.remove(sortKey(start, size));
    }

    /** End of the highest allocation. */
    public long top() {
        return top;
    }

    public long used() {
        return used;
    }

    /** Forgets all allocations. */
    public void clear() {
        sizesByStart.clear();
        startsByEnd.clear();
        gapsBySize.clear();
        top = used = 0;
    }

    public long take(long size) {
        if (size <= 0 || size % unit != 0) throw new IllegalArgumentException("size " + size);
        used += size;
        // The iterator starts behind this key, so at the first gap of at least this size.
        var fit = gapsBySize.iterator(sortKey(0, size) - 1);
        if (!fit.hasNext()) {
            long at = top;
            top += size;
            return at;
        }
        long key = fit.nextLong(), at = (key & 0xffffffffL) * unit, gapSize = (key >>> 32) * unit;
        removeGap(at, gapSize);
        if (gapSize > size) addGap(at + size, gapSize - size);
        return at;
    }

    public void free(long at, long size) {
        used -= size;
        long previousStart = startsByEnd.get(at);
        if (previousStart >= 0) {
            removeGap(previousStart, at - previousStart);
            size += at - previousStart;
            at = previousStart;
        }
        long nextSize = sizesByStart.get(at + size);
        if (nextSize >= 0) {
            removeGap(at + size, nextSize);
            size += nextSize;
        }
        if (at + size == top) top = at;
        else addGap(at, size);
    }
}
