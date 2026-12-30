package dev.kxnar.bta.worldgen;

import net.minecraft.core.world.noise.ImprovedPerlinNoise;

/**
 * One layer of BTA's Perlin noise, with the same results to the last bit.
 *
 * <p>Ken Perlin explains the algorithm at https://mrl.cs.nyu.edu/~perlin/noise/. In short: space is divided into cubes with
 * a side of 1, and each corner has a gradient, which is one of 16 directions. A table of shuffled numbers picks it by the
 * position of the corner. For a sample, each of the eight corners around it gives the dot product of its gradient and the
 * way from the corner to the sample, and these eight numbers are mixed.
 *
 * <p>BTA needs whole grids of samples. This is faster than taking one after the other, because
 *
 * <ul>
 *   <li>what depends only on the height is computed once and used for every column of samples,
 *   <li>the part of the dot products without the height is computed once for each column,
 *   <li>samples that do not matter can be left out, see {@link #noteUnneeded}.
 * </ul>
 */
public final class PerlinNoise {
    /** The numbers 0 to 255 in random order, twice in a row, so that an index may go past the end of the first. */
    private final int[] shuffled;

    private final double offsetX, offsetY, offsetZ;

    private final ImprovedPerlinNoise.LegacyNoiseType type;

    public PerlinNoise(
            int[] shuffled, double offsetX, double offsetY, double offsetZ, ImprovedPerlinNoise.LegacyNoiseType type) {
        this.shuffled = shuffled;
        this.offsetX = offsetX;
        this.offsetY = offsetY;
        this.offsetZ = offsetZ;
        this.type = type;
    }

    /** Arrays that a thread uses again for each grid. */
    private static final class Scratch {
        /** For each sample along one axis: the number of its cube, its position in the cube, and {@link #fade} of that. */
        int[] cubes = new int[33];

        double[] positions = new double[33], fades = new double[33];
        /** See {@link PerlinNoise#flatParts}. For each of the four vertical edges of a cube, one for each gradient. */
        final double[] flatParts = new double[4 * 16];

        /** For {@link #noteUnneeded}. Reused across chunks to avoid allocations. */
        boolean[] lowNeeded = {}, highNeeded = {};

        int neededLength;
        /** One of the two above, or null if all samples are needed. */
        boolean[] needed;

        void prepare(int size, double start, double scale, double offset, boolean farLands) {
            if (cubes.length < size) {
                cubes = new int[size];
                positions = new double[size];
                fades = new double[size];
            }
            for (int i = 0; i < size; i++) {
                double y = (start + i) * scale + offset, floor = floor(y, farLands);
                // The pattern repeats after 256 cubes, and & 255 is the remainder, also for negative numbers.
                cubes[i] = (int) floor & 255;
                positions[i] = y - floor;
                fades[i] = fade(y - floor);
            }
        }
    }

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    // ---- Leaving samples out.

    /**
     * Finds out which samples of the next two grids matter. BTA mixes two noises, "low" and "high", to get the density of
     * the ground, and the "main" noise says how much of each to take. Often that is all of one and nothing of the other.
     */
    public static void noteUnneeded(double[] main) {
        Scratch scratch = SCRATCH.get();
        int len = main.length;
        if (scratch.lowNeeded.length < len) {
            scratch.lowNeeded = new boolean[len];
            scratch.highNeeded = new boolean[len];
        }
        scratch.neededLength = len;
        boolean[] low = scratch.lowNeeded, high = scratch.highNeeded;
        for (int i = 0; i < len; i++) {
            double shareOfHigh = (main[i] / 10.0 + 1.0) / 2.0;
            // Not shareOfHigh <= 1.0, which would be false for NaN.
            low[i] = !(shareOfHigh > 1.0);
            high[i] = !(shareOfHigh < 0.0);
        }
    }

    /** From now on this thread computes only those samples that matter in the "high" or in the "low" noise. */
    public static void skipUnneeded(boolean high) {
        Scratch scratch = SCRATCH.get();
        scratch.needed = high ? scratch.highNeeded : scratch.lowNeeded;
    }

    /** From now on this thread computes all samples again. */
    public static void skipNothing() {
        SCRATCH.get().needed = null;
    }

    // ---- The noise.

    /**
     * Adds {@code amplitude} times the noise to each sample of a grid. They are in the order of x, z and then y.
     *
     * @param out may be null or have the wrong size, and then a new one is made
     */
    public double[] addRegion(
            double[] out,
            double x,
            double y,
            double z,
            int sizeX,
            int sizeY,
            int sizeZ,
            double scaleX,
            double scaleY,
            double scaleZ,
            double amplitude) {
        if (out == null || out.length != sizeX * sizeY * sizeZ) out = new double[sizeX * sizeY * sizeZ];
        if (sizeY == 1 && type.handleEdgeCaseY) addMap(out, x, z, sizeX, sizeZ, scaleX, scaleZ, amplitude);
        // With y in place of z. BTA uses offsetZ for it nonetheless, and so does addMap.
        else if (sizeZ == 1 && type.handleEdgeCaseZ) addMap(out, x, y, sizeX, sizeY, scaleX, scaleY, amplitude);
        else addVolume(out, x, y, z, sizeX, sizeY, sizeZ, scaleX, scaleY, scaleZ, amplitude);
        return out;
    }

    /** With "far lands", BTA rounds in a way that goes wrong millions of blocks from the centre of the world. */
    private static double floor(double value, boolean farLands) {
        if (!farLands) return Math.floor(value);
        int whole = (int) value;
        return value < whole ? whole - 1 : whole;
    }

    /** Perlin's 6t^5 - 15t^4 + 10t^3, which goes smoothly from 0 to 1. */
    private static double fade(double t) {
        return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
    }

    private static double mix(double share, double from, double to) {
        return from + share * (to - from);
    }

    /** The 16 gradients. In each, one of the three numbers is 0 and the others are -1 or 1. */
    private static final double[] GRADIENT_X = new double[16], GRADIENT_Y = new double[16], GRADIENT_Z = new double[16];
    /** The gradients that BTA uses for flat maps, which have no y. */
    private static final double[] MAP_X = new double[16], MAP_Z = new double[16];

    /*
     * Perlin's grad function picks the gradient from the lowest four bits of a number. Bit 0 is the sign of the first
     * coordinate and bit 1 that of the second. The upper two bits say which coordinates these are:
     *
     *   number     first  second
     *   0 to 3     x      y
     *   4 to 7     x      z
     *   8 to 11    y      z
     *   12 and 14  y      x
     *   13 and 15  y      z
     */
    static {
        for (int i = 0; i < 16; i++) {
            double first = (i & 1) == 0 ? 1 : -1, second = (i & 2) == 0 ? 1 : -1;
            boolean secondIsX = i == 12 || i == 14;
            (i < 8 ? GRADIENT_X : GRADIENT_Y)[i] = first;
            (i < 4 ? GRADIENT_Y : secondIsX ? GRADIENT_X : GRADIENT_Z)[i] = second;
            MAP_X[i] = i < 8 ? first : secondIsX ? second : 0;
            MAP_Z[i] = i < 4 || secondIsX ? 0 : second;
        }
    }

    /** A flat grid. The names of the variables are explained in {@link #addVolume}, which has one more dimension. */
    private void addMap(
            double[] out, double x, double z, int sizeX, int sizeZ, double scaleX, double scaleZ, double amplitude) {
        int[] p = shuffled;
        Scratch scratch = SCRATCH.get();
        scratch.prepare(sizeZ, z, scaleZ, offsetZ, type.doFarLands);
        double[] insideZ = scratch.positions, fades = scratch.fades;
        int[] cubes = scratch.cubes;
        int i = 0;
        for (int xi = 0; xi < sizeX; xi++) {
            double x0 = (x + xi) * scaleX + offsetX, floorX = floor(x0, type.doFarLands);
            int cubeX = (int) floorX & 255;
            x0 -= floorX;
            double x1 = x0 - 1.0, fadeX = fade(x0);
            int row0 = p[p[cubeX]], row1 = p[p[cubeX + 1]];
            int zi = 0;
            while (zi < sizeZ) {
                // First the four corners of a square, and then all samples in it.
                int cubeZ = cubes[zi];
                int g00 = p[row0 + cubeZ] & 15, g10 = p[row1 + cubeZ] & 15;
                int g01 = p[row0 + cubeZ + 1] & 15, g11 = p[row1 + cubeZ + 1] & 15;
                double byX00 = MAP_X[g00] * x0, byX10 = MAP_X[g10] * x1;
                double byX01 = MAP_X[g01] * x0, byX11 = MAP_X[g11] * x1;
                do {
                    double z0 = insideZ[zi], z1 = z0 - 1.0;
                    double near = mix(fadeX, byX00 + MAP_Z[g00] * z0, byX10 + MAP_Z[g10] * z0);
                    double far = mix(fadeX, byX01 + MAP_Z[g01] * z1, byX11 + MAP_Z[g11] * z1);
                    out[i++] += mix(fades[zi], near, far) * amplitude;
                    zi++;
                } while (zi < sizeZ && cubes[zi] == cubeZ);
            }
        }
    }

    /**
     * A grid with all three dimensions. A 0 or 1 at the end of a name stands for the lower or upper end of the current cube
     * along x. So x0 is the way from the lower end to the sample, and x1 = x0 - 1 is the way from the upper end. "Near" and
     * "far" are the lower and upper end along z.
     */
    private void addVolume(
            double[] out,
            double x,
            double y,
            double z,
            int sizeX,
            int sizeY,
            int sizeZ,
            double scaleX,
            double scaleY,
            double scaleZ,
            double amplitude) {
        int[] p = shuffled;
        Scratch scratch = SCRATCH.get();
        scratch.prepare(sizeY, y, scaleY, offsetY, type.doFarLands);
        double[] heights = scratch.positions, fades = scratch.fades, flat = scratch.flatParts;
        int[] cubes = scratch.cubes;
        boolean[] needed = scratch.needed;
        if (needed != null && scratch.neededLength != out.length) needed = null;

        int i = 0;
        for (int xi = 0; xi < sizeX; xi++) {
            double x0 = (x + xi) * scaleX + offsetX, floorX = floor(x0, type.doFarLands);
            int cubeX = (int) floorX & 255;
            x0 -= floorX;
            double fadeX = fade(x0);
            int slice0 = p[cubeX], slice1 = p[cubeX + 1];
            for (int zi = 0; zi < sizeZ; zi++) {
                double z0 = (z + zi) * scaleZ + offsetZ, floorZ = floor(z0, type.doFarLands);
                int cubeZ = (int) floorZ & 255;
                z0 -= floorZ;
                double fadeZ = fade(z0);
                flatParts(flat, 0, x0, z0);
                flatParts(flat, 16, x0 - 1.0, z0);
                flatParts(flat, 32, x0, z0 - 1.0);
                flatParts(flat, 48, x0 - 1.0, z0 - 1.0);

                // The values at the corners, already mixed along x. This looks wrong and is wrong: they depend on the
                // height, but BTA only computes them for the lowest sample in each cube and uses them for all others.
                // Every hill in the game has its shape because of that, so we have to do the same.
                double bottomNear = 0, topNear = 0, bottomFar = 0, topFar = 0;
                int lowestInCube = 0;
                boolean newCube = true;
                for (int yi = 0; yi < sizeY; yi++, i++) {
                    if (yi != 0 && cubes[yi] != cubes[yi - 1]) {
                        lowestInCube = yi;
                        newCube = true;
                    }
                    if (needed != null && !needed[i]) continue;
                    if (newCube) {
                        newCube = false;
                        int column0 = slice0 + cubes[yi], column1 = slice1 + cubes[yi];
                        int bottom0 = p[column0] + cubeZ, top0 = p[column0 + 1] + cubeZ;
                        int bottom1 = p[column1] + cubeZ, top1 = p[column1 + 1] + cubeZ;
                        double y0 = heights[lowestInCube], y1 = y0 - 1.0;
                        bottomNear = mix(fadeX, corner(flat, 0, p[bottom0], y0), corner(flat, 16, p[bottom1], y0));
                        topNear = mix(fadeX, corner(flat, 0, p[top0], y1), corner(flat, 16, p[top1], y1));
                        bottomFar =
                                mix(fadeX, corner(flat, 32, p[bottom0 + 1], y0), corner(flat, 48, p[bottom1 + 1], y0));
                        topFar = mix(fadeX, corner(flat, 32, p[top0 + 1], y1), corner(flat, 48, p[top1 + 1], y1));
                    }
                    double near = mix(fades[yi], bottomNear, topNear), far = mix(fades[yi], bottomFar, topFar);
                    out[i] += mix(fadeZ, near, far) * amplitude;
                }
            }
        }
    }

    /**
     * The dot product of each of the 16 gradients with (x, ?, z), without the part for the height. All corners on one
     * vertical edge of a cube share these.
     *
     * @param edge where to put them in {@code flat}
     */
    private static void flatParts(double[] flat, int edge, double x, double z) {
        for (int i = 0; i < 16; i++) flat[edge + i] = GRADIENT_X[i] * x + GRADIENT_Z[i] * z;
    }

    /** The complete dot product for a corner that has this number in the shuffled table. */
    private static double corner(double[] flat, int edge, int number, double y) {
        int gradient = number & 15;
        return flat[edge + gradient] + GRADIENT_Y[gradient] * y;
    }
}
