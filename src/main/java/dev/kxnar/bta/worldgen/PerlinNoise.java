package dev.kxnar.bta.worldgen;

/**
 * Bit-exact fast path for ImprovedPerlinNoise.addRegion.
 * Eliminates duplicate fastFloor evaluations and hoists immutable fields while
 * preserving IEEE-754 evaluation order and legacy edge-case branches.
 */
public final class PerlinNoise {
    private PerlinNoise() {}

    private static double floor(double value, boolean farLands) {
        if (farLands) {
            int i = (int) value;
            if (value < (double) i) --i;
            return i;
        }
        return Math.floor(value);
    }

    private static double fade(double t) {
        return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
    }

    private static double lerp(double t, double a, double b) {
        return a + t * (b - a);
    }

    public static double[] addRegion(
            int[] p,
            double xo,
            double yo,
            double zo,
            boolean edgeY,
            boolean edgeZ,
            boolean farLands,
            double[] out,
            double x,
            double y,
            double z,
            int xSize,
            int ySize,
            int zSize,
            double xScale,
            double yScale,
            double zScale,
            double amplitude) {
        if (out == null || out.length != xSize * ySize * zSize) {
            out = new double[xSize * ySize * zSize];
        }
        if (ySize == 1 && edgeY) {
            flat(p, xo, zo, farLands, out, x, z, xSize, zSize, xScale, zScale, amplitude);
        } else if (zSize == 1 && edgeZ) {
            flat(p, xo, zo, farLands, out, x, y, xSize, ySize, xScale, yScale, amplitude);
        } else {
            add3D(p, xo, yo, zo, farLands, out, x, y, z, xSize, ySize, zSize, xScale, yScale, zScale, amplitude);
        }
        return out;
    }

    /** By hash, how a gradient whose y is 0 weighs x and z. Every weight is -1, 0 or 1. */
    private static final double[] ACROSS = new double[16], ALONG = new double[16];

    static {
        for (int h = 0; h < 16; h++) {
            double u = (h & 1) == 0 ? 1 : -1, v = (h & 2) == 0 ? 1 : -1;
            boolean x = h == 12 || h == 14;
            ACROSS[h] = h < 8 ? u : x ? v : 0;
            ALONG[h] = h < 4 || x ? 0 : v;
        }
    }

    /** One layer of samples. BTA has this twice, for a missing y and a missing z, with the same steps in both. */
    private static void flat(
            int[] p,
            double xo,
            double zo,
            boolean farLands,
            double[] out,
            double x,
            double z,
            int xSize,
            int zSize,
            double xScale,
            double zScale,
            double amplitude) {
        Work work = WORK.get();
        work.heights(zSize);
        double[] zs = work.ys, fades = work.fades;
        int[] cells = work.cells;
        for (int zi = 0; zi < zSize; ++zi) {
            double zz = (z + (double) zi) * zScale + zo;
            double fz = floor(zz, farLands);
            cells[zi] = (int) fz & 0xFF;
            zz -= fz;
            zs[zi] = zz;
            fades[zi] = fade(zz);
        }
        for (int xi = 0, i = 0; xi < xSize; ++xi) {
            double xx = (x + (double) xi) * xScale + xo;
            double fx = floor(xx, farLands);
            int X = (int) fx & 0xFF;
            xx -= fx;
            double u = fade(xx);
            int pA = p[p[X]];
            int pB = p[p[X + 1]];
            double xx1 = xx - 1.0;
            for (int zi = 0; zi < zSize; ) {
                int Z = cells[zi];
                int a = p[pA + Z] & 15, b = p[pB + Z] & 15, c = p[pA + Z + 1] & 15, d = p[pB + Z + 1] & 15;
                double ax = ACROSS[a] * xx, bx = ACROSS[b] * xx1, cx = ACROSS[c] * xx, dx = ACROSS[d] * xx1;
                double az = ALONG[a], bz = ALONG[b], cz = ALONG[c], dz = ALONG[d];
                do {
                    double zz = zs[zi], zz1 = zz - 1.0;
                    out[i] = out[i]
                            + lerp(
                                            fades[zi],
                                            lerp(u, ax + az * zz, bx + bz * zz),
                                            lerp(u, cx + cz * zz1, dx + dz * zz1))
                                    * amplitude;
                    i++;
                } while (++zi < zSize && cells[zi] == Z);
            }
        }
    }

    // No callbacks inside the sampling loop. Chunk generation and the density
    // worker must not share their scratch coordinates.
    private static final class Work {
        final double[] flat = new double[64];
        // Every column of samples has the same heights.
        double[] ys = new double[33], fades = new double[33];
        int[] cells = new int[33];
        /** Samples that somebody will read, or null for all of them. */
        boolean[] wanted;

        boolean[] low = new boolean[0], high = low;

        void heights(int size) {
            if (cells.length >= size) return;
            ys = new double[size];
            fades = new double[size];
            cells = new int[size];
        }
    }

    private static final ThreadLocal<Work> WORK = ThreadLocal.withInitial(Work::new);

    /** Which of the two limits each point of BTA's density depends on, by its main noise. */
    public static void choose(double[] main) {
        Work work = WORK.get();
        if (work.low.length != main.length) {
            work.low = new boolean[main.length];
            work.high = new boolean[main.length];
        }
        for (int i = 0; i < main.length; i++) {
            double mix = (main[i] / 10.0 + 1.0) / 2.0;
            work.low[i] = !(mix > 1.0);
            work.high[i] = !(mix < 0.0);
        }
    }

    /** Until {@link #all}, noise volumes on this thread leave out what nobody reads. */
    public static void only(boolean high) {
        Work work = WORK.get();
        work.wanted = high ? work.high : work.low;
    }

    public static void all() {
        WORK.get().wanted = null;
    }

    /** By hash, how a gradient weighs x, y and z. One of the three is 0, the others are -1 or 1. */
    private static final double[] GX = new double[16], GY = new double[16], GZ = new double[16];

    static {
        for (int h = 0; h < 16; h++) {
            double u = (h & 1) == 0 ? 1 : -1, v = (h & 2) == 0 ? 1 : -1;
            (h < 8 ? GX : GY)[h] = u;
            (h < 4 ? GY : h == 12 || h == 14 ? GX : GZ)[h] = v;
        }
    }

    /** The part of all sixteen gradients that does not change with the height. */
    private static void level(double[] flat, int base, double x, double z) {
        for (int hash = 0; hash < 16; hash++) flat[base + hash] = GX[hash] * x + GZ[hash] * z;
    }

    private static double slope(double[] flat, int base, int hash, double y) {
        int h = hash & 15;
        return flat[base + h] + GY[h] * y;
    }

    private static void add3D(
            int[] p,
            double xo,
            double yo,
            double zo,
            boolean farLands,
            double[] out,
            double x,
            double y,
            double z,
            int xSize,
            int ySize,
            int zSize,
            double xScale,
            double yScale,
            double zScale,
            double amplitude) {
        double lerpedX = 0.0;
        double lerpedXNegY = 0.0;
        double lerpedXNegZ = 0.0;
        double lerpedXNegYNegZ = 0.0;
        int i = 0;
        Work work = WORK.get();
        work.heights(ySize);
        double[] flat = work.flat, ys = work.ys, fades = work.fades;
        int[] cells = work.cells;
        boolean[] wanted = work.wanted;
        if (wanted != null && wanted.length != out.length) wanted = null;
        for (int yi = 0; yi < ySize; ++yi) {
            double yy = (y + (double) yi) * yScale + yo;
            double fy = floor(yy, farLands);
            cells[yi] = (int) fy & 0xFF;
            yy -= fy;
            ys[yi] = yy;
            fades[yi] = fade(yy);
        }
        for (int xi = 0; xi < xSize; ++xi) {
            double xx = (x + (double) xi) * xScale + xo;
            double fx = floor(xx, farLands);
            int X = (int) fx & 0xFF;
            xx -= fx;
            double u = fade(xx);
            int pX = p[X];
            int pX1 = p[X + 1];
            for (int zi = 0; zi < zSize; ++zi) {
                double zz = (z + (double) zi) * zScale + zo;
                double fz = floor(zz, farLands);
                int Z = (int) fz & 0xFF;
                zz -= fz;
                double w = fade(zz);
                level(flat, 0, xx, zz);
                level(flat, 16, xx - 1.0, zz);
                level(flat, 32, xx, zz - 1.0);
                level(flat, 48, xx - 1.0, zz - 1.0);
                // BTA keeps the gradients of the first sample in each cell for the others in it.
                int first = 0;
                boolean stale = true;
                for (int yi = 0; yi < ySize; ++yi, ++i) {
                    if (yi != 0 && cells[yi] != cells[yi - 1]) {
                        first = yi;
                        stale = true;
                    }
                    if (wanted != null && !wanted[i]) continue;
                    if (stale) {
                        stale = false;
                        int Y = cells[yi];
                        int A = pX + Y;
                        int AA = p[A] + Z;
                        int AB = p[A + 1] + Z;
                        int B = pX1 + Y;
                        int BA = p[B] + Z;
                        int BB = p[B + 1] + Z;
                        double yy = ys[first], yy1 = yy - 1.0;
                        lerpedX = lerp(u, slope(flat, 0, p[AA], yy), slope(flat, 16, p[BA], yy));
                        lerpedXNegY = lerp(u, slope(flat, 0, p[AB], yy1), slope(flat, 16, p[BB], yy1));
                        lerpedXNegZ = lerp(u, slope(flat, 32, p[AA + 1], yy), slope(flat, 48, p[BA + 1], yy));
                        lerpedXNegYNegZ = lerp(u, slope(flat, 32, p[AB + 1], yy1), slope(flat, 48, p[BB + 1], yy1));
                    }
                    double v = fades[yi];
                    double lerpedXY = lerp(v, lerpedX, lerpedXNegY);
                    double lerpedXYNegZ = lerp(v, lerpedXNegZ, lerpedXNegYNegZ);
                    out[i] = out[i] + lerp(w, lerpedXY, lerpedXYNegZ) * amplitude;
                }
            }
        }
    }
}
