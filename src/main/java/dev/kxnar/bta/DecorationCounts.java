package dev.kxnar.bta;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;

/** Number of loaded neighbours around each centre, excluding the centre itself. */
public final class DecorationCounts {
    private final Long2ByteOpenHashMap neighbours = new Long2ByteOpenHashMap();
    private int tracked;
    private boolean valid = true;

    private static long key(int x, int z) {
        return ((long)x << 32) | (z & 0xffffffffL);
    }

    public void change(int x, int z, int delta) {
        if (!valid) return;
        tracked += delta;
        for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) {
            if ((i | j) == 0) continue;
            long slot = key(x+i, z+j);
            int count = neighbours.addTo(slot, (byte)delta) + delta;
            if (count < 0 || count > 8) {
                invalidate();
                return;
            }
            if (count == 0) neighbours.remove(slot);
        }
    }

    public void invalidate() { valid = false; neighbours.clear(); }
    public void clear() { neighbours.clear(); valid = true; tracked = 0; }

    public boolean incomplete(int x, int z, int residents) {
        return valid && tracked == residents && neighbours.get(key(x,z)) < 8;
    }
}
