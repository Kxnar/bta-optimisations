package dev.kxnar.bta;

import java.util.TreeMap;

/** Index interior gaps by the position of the live entry on their left. */
public final class GapIndex {
    private final TreeMap<Long,Long> gaps = new TreeMap<>();

    public void change(long position, long size, long nextPosition) {
        long available = nextPosition - position - size;
        if (available > 0) gaps.put(position, available);
        else if (!gaps.isEmpty()) gaps.remove(position);
    }

    public void forget(long position) {
        if (!gaps.isEmpty()) gaps.remove(position);
    }

    public long firstFit(long bytes) {
        if (gaps.isEmpty()) return -1;
        for (var gap : gaps.entrySet()) {
            // The pinned allocator rejects exact fits, even though the Rust slab accepts them.
            if (gap.getValue() > bytes) return gap.getKey();
        }
        return -1;
    }
}
