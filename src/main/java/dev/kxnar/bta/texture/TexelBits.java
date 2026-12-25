package dev.kxnar.bta.texture;

/**
 * One bit for each texel (pixel) of a picture. At first all are 0, and they take no memory until one is set.
 *
 * <p>The bits are in an array of longs, row by row: bit number {@code i = y * width + x} is in {@code words[i >> 6]}, because
 * {@code i >> 6} is {@code i / 64}. Within that long it is bit {@code i % 64}. Nobody has to compute that, because Java only
 * uses the lowest six bits of a number to shift by, so {@code 1L << i} is the same as {@code 1L << i % 64}.
 */
public final class TexelBits {
    private final int width, height;
    /** Null while all bits are 0. */
    private long[] words;

    public TexelBits(int width, int height) {
        this.width = width;
        this.height = height;
    }

    public TexelBits copy() {
        var copy = new TexelBits(width, height);
        if (words != null) copy.words = words.clone();
        return copy;
    }

    public boolean get(int x, int y) {
        int i = y * width + x;
        return words != null && (words[i >> 6] >>> i & 1) != 0;
    }

    public void set(int x, int y, boolean on) {
        if (words == null) {
            if (!on) return;
            words = new long[width * height + 63 >> 6]; // divided by 64 and rounded up
        }
        int i = y * width + x;
        if (on) words[i >> 6] |= 1L << i;
        else words[i >> 6] &= ~(1L << i);
    }

    /** Sets all bits of an area. */
    public void fill(int x, int y, int areaWidth, int areaHeight) {
        for (int j = y; j < y + areaHeight; j++) {
            for (int i = x; i < x + areaWidth; i++) set(i, j, true);
        }
    }

    public void fill() {
        fill(0, 0, width, height);
    }

    /**
     * Whether any texel in this rectangle is set.
     *
     * @param u0,v0,u1,v1 the corners as texture coordinates, from 0 to 1. Those of icons lie between two texels, except for
     *     a rounding error
     */
    public boolean anyIn(float u0, float v0, float u1, float v1) {
        if (words == null) return false;
        if (!(u0 >= 0 && v0 >= 0 && u1 <= 1 && v1 <= 1)) return true;
        int left = first(u0, width), right = end(u1, width), bottom = end(v1, height);
        for (int y = first(v0, height); y < bottom; y++) {
            int end = y * width + right;
            // Up to 64 texels at once. (i | 63) + 1 is the next multiple of 64: 70 | 63 = 127, and 127 + 1 = 128.
            for (int i = y * width + left; i < end; i = (i | 63) + 1) {
                long rest = words[i >> 6] >>> i; // bit 0 is texel i now
                if (end - i < 64) rest &= (1L << end - i) - 1; // keeps only the lowest end - i bits
                if (rest != 0) return true;
            }
        }
        return false;
    }

    private static final float ROUNDING = .01f;

    private static int first(float coordinate, int size) {
        return (int) (coordinate * size + ROUNDING);
    }

    private static int end(float coordinate, int size) {
        return Math.min(size, (int) Math.ceil(coordinate * size - ROUNDING));
    }
}
