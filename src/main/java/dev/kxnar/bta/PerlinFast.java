package dev.kxnar.bta;

/**
 * Bit-exact fast path for ImprovedPerlinNoise.addRegion.
 * Eliminates duplicate fastFloor evaluations and hoists immutable fields while
 * preserving IEEE-754 evaluation order and legacy edge-case branches.
 */
public final class PerlinFast {
    private PerlinFast() {}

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

    private static double grad2(int hash, double x, double y) {
        int h = hash & 15;
        double u = (double) (1 - ((h & 8) >> 3)) * x;
        double v = h < 4 ? 0.0 : (h == 12 || h == 14 ? x : y);
        return ((h & 1) != 0 ? -u : u) + ((h & 2) != 0 ? -v : v);
    }

    private static double grad(int hash, double x, double y, double z) {
        int h = hash & 15;
        double u = h < 8 ? x : y;
        double v = h < 4 ? y : (h == 12 || h == 14 ? x : z);
        return ((h & 1) == 0 ? u : -u) + ((h & 2) == 0 ? v : -v);
    }

    public static double[] addRegion(int[] p, double xo, double yo, double zo,
                                     boolean edgeY, boolean edgeZ, boolean farLands,
                                     double[] out, double x, double y, double z,
                                     int xSize, int ySize, int zSize,
                                     double xScale, double yScale, double zScale, double amplitude) {
        if (out == null || out.length != xSize * ySize * zSize) {
            out = new double[xSize * ySize * zSize];
        }
        if (ySize == 1 && edgeY) {
            addY1(p, xo, zo, farLands, out, x, z, xSize, zSize, xScale, zScale, amplitude);
        } else if (zSize == 1 && edgeZ) {
            addZ1(p, xo, zo, farLands, out, x, y, xSize, ySize, xScale, yScale, amplitude);
        } else {
            add3D(p, xo, yo, zo, farLands, out, x, y, z, xSize, ySize, zSize, xScale, yScale, zScale, amplitude);
        }
        return out;
    }

    private static void addY1(int[] p, double xo, double zo, boolean farLands,
                              double[] out, double x, double z, int xSize, int zSize,
                              double xScale, double zScale, double amplitude) {
        int i = 0;
        for (int xi = 0; xi < xSize; ++xi) {
            double xx = (x + (double) xi) * xScale + xo;
            double fx = floor(xx, farLands);
            int X = (int) fx & 0xFF;
            xx -= fx;
            double u = fade(xx);
            int pA = p[p[X]];
            int pB = p[p[X + 1]];
            double xx1 = xx - 1.0;
            for (int zi = 0; zi < zSize; ++zi) {
                double zz = (z + (double) zi) * zScale + zo;
                double fz = floor(zz, farLands);
                int Z = (int) fz & 0xFF;
                zz -= fz;
                double w = fade(zz);
                int AA = pA + Z;
                int BA = pB + Z;
                double zz1 = zz - 1.0;
                double value = lerp(w,
                        lerp(u, grad2(p[AA], xx, zz), grad(p[BA], xx1, 0.0, zz)),
                        lerp(u, grad(p[AA + 1], xx, 0.0, zz1), grad(p[BA + 1], xx1, 0.0, zz1)));
                out[i] = out[i] + value * amplitude;
                i++;
            }
        }
    }

    private static void addZ1(int[] p, double xo, double zo, boolean farLands,
                              double[] out, double x, double y, int xSize, int ySize,
                              double xScale, double yScale, double amplitude) {
        int i = 0;
        for (int xi = 0; xi < xSize; ++xi) {
            double xx = (x + (double) xi) * xScale + xo;
            double fx = floor(xx, farLands);
            int X = (int) fx & 0xFF;
            xx -= fx;
            double u = fade(xx);
            int pA = p[p[X]];
            int pB = p[p[X + 1]];
            double xx1 = xx - 1.0;
            for (int yi = 0; yi < ySize; ++yi) {
                double yy = (y + (double) yi) * yScale + zo;
                double fy = floor(yy, farLands);
                int Y = (int) fy & 0xFF;
                yy -= fy;
                double v = fade(yy);
                int AA = pA + Y;
                int BA = pB + Y;
                double yy1 = yy - 1.0;
                double value = lerp(v,
                        lerp(u, grad2(p[AA], xx, yy), grad(p[BA], xx1, 0.0, yy)),
                        lerp(u, grad(p[AA + 1], xx, 0.0, yy1), grad(p[BA + 1], xx1, 0.0, yy1)));
                out[i] = out[i] + value * amplitude;
                i++;
            }
        }
    }

    // Every corner chooses two signed coordinates. Precompute the selectors
    // once, keeping the original order of the two operands (including -0).
    // No callbacks inside the sampling loop. Chunk generation and the density
    // worker must not share their scratch coordinates.
    private static final class Work {
        final double[] values = new double[12];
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

    public static void all() { WORK.get().wanted = null; }

    private static final byte[] FIRST = new byte[8 * 16], SECOND = new byte[8 * 16];
    static {
        for (int corner=0; corner<8; corner++) {
            int x=(corner&1)*2, y=4+(corner&2), z=8+((corner&4)>>1);
            for (int h=0; h<16; h++) {
                int u=h<8 ? x : y;
                int v=h<4 ? y : (h==12 || h==14 ? x : z);
                FIRST[corner*16+h]=(byte)(u+(h&1));
                SECOND[corner*16+h]=(byte)(v+((h>>1)&1));
            }
        }
    }

    private static void axis(double[] values, int base, double t) {
        values[base]=t;
        values[base+1]=-t;
        values[base+2]=t-1.0;
        values[base+3]=-(t-1.0);
    }

    private static double corner(double[] values, int corner, int hash) {
        int k=corner*16+(hash&15);
        return values[FIRST[k]]+values[SECOND[k]];
    }

    private static void add3D(int[] p, double xo, double yo, double zo, boolean farLands,
                              double[] out, double x, double y, double z,
                              int xSize, int ySize, int zSize,
                              double xScale, double yScale, double zScale, double amplitude) {
        double lerpedX = 0.0;
        double lerpedXNegY = 0.0;
        double lerpedXNegZ = 0.0;
        double lerpedXNegYNegZ = 0.0;
        int i = 0;
        Work work = WORK.get();
        work.heights(ySize);
        double[] values = work.values, ys = work.ys, fades = work.fades;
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
            axis(values, 0, xx);
            for (int zi = 0; zi < zSize; ++zi) {
                double zz = (z + (double) zi) * zScale + zo;
                double fz = floor(zz, farLands);
                int Z = (int) fz & 0xFF;
                zz -= fz;
                double w = fade(zz);
                axis(values, 8, zz);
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
                        axis(values, 4, ys[first]);
                        lerpedX = lerp(u, corner(values, 0, p[AA]), corner(values, 1, p[BA]));
                        lerpedXNegY = lerp(u, corner(values, 2, p[AB]), corner(values, 3, p[BB]));
                        lerpedXNegZ = lerp(u, corner(values, 4, p[AA + 1]), corner(values, 5, p[BA + 1]));
                        lerpedXNegYNegZ = lerp(u, corner(values, 6, p[AB + 1]), corner(values, 7, p[BB + 1]));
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
