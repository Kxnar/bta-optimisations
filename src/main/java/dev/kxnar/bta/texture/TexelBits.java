package dev.kxnar.bta.texture;

/** One bit for each texel of a picture. All are clear at first, and take no memory until one is set. */
public final class TexelBits {
    private final int width, height;
    /** Row by row, or null while all are clear. */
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
            words = new long[width * height + 63 >> 6];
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
     * Whether any texel of this part is set.
     * @param u0,v0,u1,v1 the corners as texture coordinates. Those of icons are on the border between two texels,
     *     except for rounding.
     */
    public boolean anyIn(float u0, float v0, float u1, float v1) {
        if (words == null) return false;
        if (!(u0 >= 0 && v0 >= 0 && u1 <= 1 && v1 <= 1)) return true;
        int left = first(u0, width), right = end(u1, width), bottom = end(v1, height);
        for (int y = first(v0, height); y < bottom; y++) {
            int end = y * width + right;
            // A word at a time.
            for (int i = y * width + left; i < end; i = (i | 63) + 1) {
                long rest = words[i >> 6] >>> i;
                if (end - i < 64) rest &= (1L << end - i) - 1;
                if (rest != 0) return true;
            }
        }
        return false;
    }

    private static final float ROUNDING = .01f;

    private static int first(float at, int size) {
        return (int) (at * size + ROUNDING);
    }

    private static int end(float at, int size) {
        return Math.min(size, (int) Math.ceil(at * size - ROUNDING));
    }
}
