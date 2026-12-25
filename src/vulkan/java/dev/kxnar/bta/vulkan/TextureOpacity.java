package dev.kxnar.bta.vulkan;

import dev.kxnar.bta.mesh.AtlasTransparency;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** What the alpha of a texture's first level looks like, kept up to date with every upload. */
final class TextureOpacity {
    private final int w, h;
    // A bit per texel that is neither empty nor solid.
    private long[] partial;
    // And per texel that is not solid.
    private long[] holes;
    // Non-zero R|G (emissive) and non-zero R (colormask).
    private long[] rg, r;
    /** Who relies on what this looked like at some time. */
    private AtlasTransparency known;

    private AtlasTransparency knownEmissive, knownMask;
    /** Whether every alpha is 0 or 1, and whether all of them are 1. */
    boolean binary = true, solid = true;

    TextureOpacity(int w, int h) {
        this.w = w;
        this.h = h;
    }

    /** Four bytes per texel, alpha last. */
    void put(int x, int y, int width, int height, ByteBuffer data) {
        int basePos = data.position();
        int total = w * h + 63 >> 6;
        boolean le = data.order() == ByteOrder.LITTLE_ENDIAN;
        for (int row = 0, j = basePos; row < height; row++) {
            int at = (y + row) * w + x, end = at + width;
            for (int i = at; i < end; ) {
                int wi = i >> 6;
                int stop = Math.min(end, (wi + 1) << 6);
                int count = stop - i;
                long spanMask = count == 64 ? -1L : ((1L << count) - 1L) << i;
                long mR = 0L, mRG = 0L, mH = 0L, mP = 0L;
                for (; i < stop; i++, j += 4) {
                    int px = data.getInt(j);
                    int rv, rgv, av;
                    if (le) {
                        rv = px & 0xff;
                        rgv = px & 0xffff;
                        av = px >>> 24;
                    } else {
                        rv = px >>> 24;
                        rgv = px >>> 16;
                        av = px & 0xff;
                    }
                    long bit = 1L << i;
                    if (rv != 0) mR |= bit;
                    if (rgv != 0) mRG |= bit;
                    if (av != 255) {
                        mH |= bit;
                        if (av != 0) mP |= bit;
                        else solid = false;
                    }
                }
                if (mR != 0) {
                    if (r == null) r = new long[total];
                    r[wi] = (r[wi] & ~spanMask) | mR;
                    if (knownMask != null && knownMask.anyMissingMask(wi, mR)) knownMask.stale = true;
                } else if (r != null) r[wi] &= ~spanMask;
                if (mRG != 0) {
                    if (rg == null) rg = new long[total];
                    rg[wi] = (rg[wi] & ~spanMask) | mRG;
                    if (knownEmissive != null && knownEmissive.anyMissingEmissive(wi, mRG)) knownEmissive.stale = true;
                } else if (rg != null) rg[wi] &= ~spanMask;
                if (mH != 0) {
                    if (holes == null) holes = new long[total];
                    holes[wi] = (holes[wi] & ~spanMask) | mH;
                    if (known != null && known.anyMissingHole(wi, mH)) known.stale = true;
                } else if (holes != null) holes[wi] &= ~spanMask;
                if (mP != 0) {
                    binary = solid = false;
                    if (partial == null) partial = new long[total];
                    partial[wi] = (partial[wi] & ~spanMask) | mP;
                } else if (partial != null) partial[wi] &= ~spanMask;
            }
        }
    }

    /** Where the holes are now, plus emissive and colour-mask layers if given. */
    AtlasTransparency holes(TextureOpacity emissive, TextureOpacity mask) {
        var result = new AtlasTransparency(w, h);
        boolean hasEm = emissive != null && emissive.w == w && emissive.h == h;
        boolean hasMk = mask != null && mask.w == w && mask.h == h;
        result.copyFrom(holes, hasEm ? emissive.rg : null, hasMk ? mask.r : null);
        if (hasEm) emissive.knownEmissive = result;
        else result.markAllEmissive();
        if (hasMk) mask.knownMask = result;
        else result.markAllMask();
        return known = result;
    }

    /** Fill {@code out} with 1 where alpha==255 and 0 where alpha==0 (valid when {@link #binary}). */
    boolean fillSolid(byte[] out) {
        if (!binary || out.length != w * h) return false;
        if (holes == null) {
            Arrays.fill(out, (byte) 1);
            return true;
        }
        for (int i = 0; i < out.length; i++) out[i] = (byte) (((holes[i >> 6] >>> i) & 1L) ^ 1L);
        return true;
    }

    /** Whether every alpha in this part is 0 or 1. */
    boolean binary(float u0, float v0, float u1, float v1) {
        if (partial == null) return true;
        if (!(u0 >= 0 && v0 >= 0 && u1 <= 1 && v1 <= 1)) return false;
        int x0 = low(u0, w), x1 = high(u1, w), y1 = high(v1, h);
        for (int y = low(v0, h); y < y1; y++)
            for (int i = y * w + x0, end = y * w + x1; i < end; i = (i | 63) + 1) {
                long some = partial[i >> 6] >>> i;
                if (end - i < 64) some &= (1L << end - i) - 1;
                if (some != 0) return false;
            }
        return true;
    }

    // Borders between the images of an atlas are exact but for rounding.
    private static int low(float at, int size) {
        return (int) (at * size + .01f);
    }

    private static int high(float at, int size) {
        return Math.min(size, (int) Math.ceil(at * size - .01f));
    }
}
