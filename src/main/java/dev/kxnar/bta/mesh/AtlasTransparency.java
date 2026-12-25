package dev.kxnar.bta.mesh;

import java.util.Arrays;

/**
 * Which parts of the block atlas have none, so that a quad covers all pixels it
 * touches and its shader does not have to look. Taken when the world gets a new
 * set of meshes, as it does after every change of the textures. Moving pictures
 * may get holes later and count as having some.
 */
public final class AtlasTransparency {
    /** Null as long as nothing is known. */
    static volatile AtlasTransparency current;

    private final int w, h;
    /** Tile array grid dimensions (0 when array atlas is unavailable). */
    public int cols, rows;
    /** A bit per texel. */
    private final long[] some, emissive, mask;
    /** An upload has put a hole where there was none. */
    public volatile boolean stale;

    public AtlasTransparency(int w, int h) {
        this.w = w;
        this.h = h;
        int n = w * h + 63 >> 6;
        some = new long[n];
        emissive = new long[n];
        mask = new long[n];
    }

    public void copyFrom(long[] holes, long[] em, long[] mk) {
        if (holes != null) System.arraycopy(holes, 0, some, 0, Math.min(holes.length, some.length));
        if (em != null) System.arraycopy(em, 0, emissive, 0, Math.min(em.length, emissive.length));
        if (mk != null) System.arraycopy(mk, 0, mask, 0, Math.min(mk.length, mask.length));
    }

    public void add(int x, int y) {
        some[y * w + x >> 6] |= 1L << y * w + x;
    }

    public void addEmissive(int x, int y) {
        emissive[y * w + x >> 6] |= 1L << y * w + x;
    }

    public void addMask(int x, int y) {
        mask[y * w + x >> 6] |= 1L << y * w + x;
    }

    public void markAllEmissive() {
        Arrays.fill(emissive, -1L);
    }

    public void markAllMask() {
        Arrays.fill(mask, -1L);
    }

    public void add(int x, int y, int width, int height) {
        for (int j = y; j < y + height; j++)
            for (int i = x; i < x + width; i++) {
                add(i, j);
                addEmissive(i, j);
                addMask(i, j);
            }
    }

    public boolean at(int x, int y) {
        return (some[y * w + x >> 6] >>> y * w + x & 1) != 0;
    }

    public boolean emissiveAt(int x, int y) {
        return (emissive[y * w + x >> 6] >>> y * w + x & 1) != 0;
    }

    public boolean maskAt(int x, int y) {
        return (mask[y * w + x >> 6] >>> y * w + x & 1) != 0;
    }

    public boolean anyMissingHole(int word, long bits) {
        return (bits & ~some[word]) != 0;
    }

    public boolean anyMissingEmissive(int word, long bits) {
        return (bits & ~emissive[word]) != 0;
    }

    public boolean anyMissingMask(int word, long bits) {
        return (bits & ~mask[word]) != 0;
    }

    private boolean any(long[] bits, float u0, float v0, float u1, float v1) {
        if (!(u0 >= 0 && v0 >= 0 && u1 <= 1 && v1 <= 1)) return true;
        int x0 = (int) (u0 * w + .01f), x1 = (int) Math.ceil(u1 * w - .01f), y1 = (int) Math.ceil(v1 * h - .01f);
        for (int y = (int) (v0 * h + .01f); y < y1; y++)
            for (int i = y * w + x0, end = y * w + x1; i < end; i = (i | 63) + 1) {
                long word = bits[i >> 6] >>> i;
                if (end - i < 64) word &= (1L << end - i) - 1;
                if (word != 0) return true;
            }
        return false;
    }

    boolean none(float u0, float v0, float u1, float v1) {
        return !any(some, u0, v0, u1, v1);
    }

    boolean hasEmissive(float u0, float v0, float u1, float v1) {
        return any(emissive, u0, v0, u1, v1);
    }

    boolean hasMask(float u0, float v0, float u1, float v1) {
        return any(mask, u0, v0, u1, v1);
    }

    /** For meshes made from now on. Game thread. */
    static void refresh() {
        var store = VisibleSections.MAIN.store();
        current = store == null ? null : store.holes();
    }
}
