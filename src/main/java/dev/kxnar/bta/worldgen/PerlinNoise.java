package dev.kxnar.bta.worldgen;

import net.minecraft.core.world.noise.ImprovedPerlinNoise;
import org.joml.Math;

/**
 * One layer of BTA's Perlin noise, with the same results to the last bit.
 *
 * <p>Space is divided into cubes with a side of 1. Each of their corners has one of 16 gradients, which a table of
 * shuffled numbers picks by its position. A sample is a mix of what the gradients at the eight corners around it
 * give. BTA works out grids of samples, one after the other. This is faster because
 *
 * <ul>
 *   <li>what only depends on the height is the same for each column of samples, and is worked out once,
 *   <li>within a column only the height changes, so the other part of each gradient is worked out once for it,
 *   <li>samples that nobody will look at can be left out, see {@link #noteUnneeded}.
 * </ul>
 */
public final class PerlinNoise {
    /** BTA's table. It is there twice in a row, so that sums need not be wrapped. */
    private final int[] shuffled;
    /** Where the grid of cubes starts. */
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

    /** What a thread needs while it works on a grid. */
    private static final class Scratch {
        /** For each height: which cube it is in, how far up in that, and {@link #fade} of that. */
        int[] cubes = new int[33];

        double[] heights = new double[33], fades = new double[33];
        /** For each gradient at each of the four vertical edges of a cube: its part without the height. */
        final double[] flatParts = new double[4 * 16];

        /** For {@link #noteUnneeded}. */
        boolean[] lowNeeded = {}, highNeeded = {};
        /** One of the two or null. */
        boolean[] needed;

        /** Fills the arrays by height. */
        void prepare(int size, double start, double scale, double offset, boolean farLands) {
            if (cubes.length < size) {
                cubes = new int[size];
                heights = new double[size];
                fades = new double[size];
            }
            for (int i = 0; i < size; i++) {
                double y = (start + i) * scale + offset, floor = floor(y, farLands);
                cubes[i] = (int) floor & 255;
                heights[i] = y - floor;
                fades[i] = fade(y - floor);
            }
        }
    }

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    // ---- Leaving samples out.

    /**
     * The density of the ground lies between two noises, and a third says how near to each. Where that is at
     * one end, the other noise does not matter.
     *
     * @param main the third noise
     */
    public static void noteUnneeded(double[] main) {
        Scratch scratch = SCRATCH.get();
        scratch.lowNeeded = new boolean[main.length];
        scratch.highNeeded = new boolean[main.length];
        for (int i = 0; i < main.length; i++) {
            double share = (main[i] / 10.0 + 1.0) / 2.0;
            scratch.lowNeeded[i] = !(share > 1.0);
            scratch.highNeeded[i] = !(share < 0.0);
        }
    }

    /** From now on this thread leaves out samples that the lower or the higher noise does not need. */
    public static void skipUnneeded(boolean high) {
        Scratch scratch = SCRATCH.get();
        scratch.needed = high ? scratch.highNeeded : scratch.lowNeeded;
    }

    /** From now on this thread works out all samples again. */
    public static void skipNothing() {
        SCRATCH.get().needed = null;
    }

    // ---- The noise.

    /**
     * Adds {@code amplitude} times the noise to a grid of samples, which has them by x, z and y. Makes a new one if
     * {@code out} is null or has another size.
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
        // BTA uses the z offset for y here.
        else if (sizeZ == 1 && type.handleEdgeCaseZ) addMap(out, x, y, sizeX, sizeY, scaleX, scaleY, amplitude);
        else addVolume(out, x, y, z, sizeX, sizeY, sizeZ, scaleX, scaleY, scaleZ, amplitude);
        return out;
    }

    /** With "far lands", BTA rounds in a way that goes wrong very far from the centre of the world. */
    private static double floor(double value, boolean farLands) {
        if (!farLands) return Math.floor(value);
        int whole = (int) value;
        return value < whole ? whole - 1 : whole;
    }

    private static double fade(double t) {
        return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
    }

    private static double mix(double share, double from, double to) {
        return from + share * (to - from);
    }

    /** By gradient, how much it counts x and z in a map, where there is no height. All are -1, 0 or 1. */
    private static final double[] MAP_X = new double[16], MAP_Z = new double[16];
    /** By gradient, how much it counts x, y and z. One of the three is 0, the others are -1 or 1. */
    private static final double[] GRADIENT_X = new double[16], GRADIENT_Y = new double[16], GRADIENT_Z = new double[16];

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

    /** One layer of samples. */
    private void addMap(
            double[] out, double x, double z, int sizeX, int sizeZ, double scaleX, double scaleZ, double amplitude) {
        int[] p = shuffled;
        Scratch scratch = SCRATCH.get();
        scratch.prepare(sizeZ, z, scaleZ, offsetZ, type.doFarLands);
        double[] insideZ = scratch.heights, fades = scratch.fades;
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
                // The four corners of a square, and then all samples within it.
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
        double[] heights = scratch.heights, fades = scratch.fades, flat = scratch.flatParts;
        int[] cubes = scratch.cubes;
        boolean[] needed = scratch.needed;
        if (needed != null && needed.length != out.length) needed = null;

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

                // The four horizontal edges of the current cube along x, already mixed by x. BTA keeps these
                // from the lowest sample in the cube for the others in it. That is a mistake, but it
                // gives the terrain its look.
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

    /** The part of every gradient that does not change with the height, for one vertical edge of a cube. */
    private static void flatParts(double[] flat, int edge, double x, double z) {
        for (int i = 0; i < 16; i++) flat[edge + i] = GRADIENT_X[i] * x + GRADIENT_Z[i] * z;
    }

    /** What the gradient at a corner gives for a sample. */
    private static double corner(double[] flat, int edge, int number, double y) {
        int gradient = number & 15;
        return flat[edge + gradient] + GRADIENT_Y[gradient] * y;
    }
}
