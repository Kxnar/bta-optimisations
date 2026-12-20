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

    private static void add3D(int[] p, double xo, double yo, double zo, boolean farLands,
                              double[] out, double x, double y, double z,
                              int xSize, int ySize, int zSize,
                              double xScale, double yScale, double zScale, double amplitude) {
        double lerpedX = 0.0;
        double lerpedXNegY = 0.0;
        double lerpedXNegZ = 0.0;
        double lerpedXNegYNegZ = 0.0;
        int i = 0;
        int lastY = -1;
        for (int xi = 0; xi < xSize; ++xi) {
            double xx = (x + (double) xi) * xScale + xo;
            double fx = floor(xx, farLands);
            int X = (int) fx & 0xFF;
            xx -= fx;
            double u = fade(xx);
            int pX = p[X];
            int pX1 = p[X + 1];
            double xx1 = xx - 1.0;
            for (int zi = 0; zi < zSize; ++zi) {
                double zz = (z + (double) zi) * zScale + zo;
                double fz = floor(zz, farLands);
                int Z = (int) fz & 0xFF;
                zz -= fz;
                double w = fade(zz);
                double zz1 = zz - 1.0;
                for (int yi = 0; yi < ySize; ++yi) {
                    double yy = (y + (double) yi) * yScale + yo;
                    double fy = floor(yy, farLands);
                    int Y = (int) fy & 0xFF;
                    yy -= fy;
                    double v = fade(yy);
                    if (yi == 0 || Y != lastY) {
                        lastY = Y;
                        int A = pX + Y;
                        int AA = p[A] + Z;
                        int AB = p[A + 1] + Z;
                        int B = pX1 + Y;
                        int BA = p[B] + Z;
                        int BB = p[B + 1] + Z;
                        double yy1 = yy - 1.0;
                        lerpedX = lerp(u, grad(p[AA], xx, yy, zz), grad(p[BA], xx1, yy, zz));
                        lerpedXNegY = lerp(u, grad(p[AB], xx, yy1, zz), grad(p[BB], xx1, yy1, zz));
                        lerpedXNegZ = lerp(u, grad(p[AA + 1], xx, yy, zz1), grad(p[BA + 1], xx1, yy, zz1));
                        lerpedXNegYNegZ = lerp(u, grad(p[AB + 1], xx, yy1, zz1), grad(p[BB + 1], xx1, yy1, zz1));
                    }
                    double lerpedXY = lerp(v, lerpedX, lerpedXNegY);
                    double lerpedXYNegZ = lerp(v, lerpedXNegZ, lerpedXNegYNegZ);
                    double lerpedXYZ = lerp(w, lerpedXY, lerpedXYNegZ);
                    out[i] = out[i] + lerpedXYZ * amplitude;
                    i++;
                }
            }
        }
    }
}
