package btaoptimisations.worldgen;

import java.util.Arrays;
import net.minecraft.core.util.helper.MathHelper;

/**
 * One tunnel or round room, and the two branches that it may split into. It is a list of steps, and at each of them an
 * ellipsoid is carved.
 *
 * <p>The constructor is CavesLargeFeature.generateNode without the carving. All arithmetic and all random numbers have to
 * stay exactly as they are there.
 */
final class CaveTunnel {
    private static final float QUARTER_TURN = 1.5707964f;
    /** For each step: x, y, z and half the width. */
    static final int NUMBERS_PER_STEP = 4;

    /** How near a step has to be to the centre of a column to matter to it. */
    final double maxRadius;
    /** All steps of a room are in the same place, so a column that has carved one can skip the rest. */
    final boolean isRoom;
    /** Height divided by width. */
    final double flatten;

    /** {@link #NUMBERS_PER_STEP} for each step. The first is at {@link #base}, because tunnels share arrays. */
    double[] steps;

    int base, stepCount;
    /** For each step, how many the tunnel can still take. An unsigned byte. */
    byte[] stepsLeft;

    /** Null if the tunnel does not split. */
    CaveTunnel firstBranch, secondBranch;

    /** This tunnel and its branches can only touch columns whose centre is in here. */
    double lowX = 1e30, highX = -1e30, lowZ = 1e30, highZ = -1e30;

    /** Collects the steps of a tunnel. */
    private static final class Scratch {
        double[] steps = new double[256 * NUMBERS_PER_STEP];
        byte[] stepsLeft = new byte[256];
        int count;

        void add(double x, double y, double z, double width, int left) {
            if (count == stepsLeft.length) {
                steps = Arrays.copyOf(steps, steps.length * 2);
                stepsLeft = Arrays.copyOf(stepsLeft, count * 2);
            }
            int step = count * NUMBERS_PER_STEP;
            steps[step] = x;
            steps[step + 1] = y;
            steps[step + 2] = z;
            steps[step + 3] = width;
            stepsLeft[count++] = (byte) left;
        }
    }

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    static CaveTunnel room(CaveMemory memory, long seed, double x, double y, double z, float radius) {
        var random = new SingleThreadRandom(seed);
        int length = randomLength(random);
        return new CaveTunnel(memory, random, true, x, y, z, radius, 0, 0, length / 2, length);
    }

    static CaveTunnel tunnel(
            CaveMemory memory, long seed, double x, double y, double z, float radius, float yaw, float pitch) {
        var random = new SingleThreadRandom(seed);
        return new CaveTunnel(memory, random, false, x, y, z, radius, yaw, pitch, 0, randomLength(random));
    }

    private static int randomLength(SingleThreadRandom random) {
        int longest = CaveCarver.RADIUS * 16 - 16;
        return longest - random.nextInt(longest / 4);
    }

    /** @param step the first one to take, out of {@code length} */
    private CaveTunnel(
            CaveMemory memory,
            SingleThreadRandom random,
            boolean room,
            double x,
            double y,
            double z,
            float radius,
            float yaw,
            float pitch,
            int step,
            int length) {
        isRoom = room;
        flatten = room ? 0.5 : 1;
        maxRadius = radius + 2.0f + 16.0f;
        float turn = 0, tilt = 0;
        int splitAt = random.nextInt(length / 2) + length / 4;
        boolean steep = random.nextInt(6) == 0;
        var scratch = SCRATCH.get();
        scratch.count = 0;
        for (; step < length; step++) {
            double width =
                    1.5 + (double) (MathHelper.sin((float) step * (float) Math.PI / (float) length) * radius * 1.0f);
            float flat = MathHelper.cos(pitch), rise = MathHelper.sin(pitch);
            x += (double) (MathHelper.cos(yaw) * flat);
            y += (double) rise;
            z += (double) (MathHelper.sin(yaw) * flat);
            pitch = steep ? pitch * 0.92f : pitch * 0.7f;
            pitch += tilt * 0.1f;
            yaw += turn * 0.1f;
            tilt *= 0.9f;
            turn *= 0.75f;
            tilt += (random.nextFloat() - random.nextFloat()) * random.nextFloat() * 2.0f;
            turn += (random.nextFloat() - random.nextFloat()) * random.nextFloat() * 4.0f;
            if (!room && step == splitAt && radius > 1.0f) {
                long firstSeed = random.nextLong();
                float firstRadius = random.nextFloat() * 0.5f + 0.5f;
                long secondSeed = random.nextLong();
                float secondRadius = random.nextFloat() * 0.5f + 0.5f;
                // Before the branches use the same scratch.
                keep(scratch, memory);
                pitch /= 3.0f;
                firstBranch = new CaveTunnel(
                        memory,
                        new SingleThreadRandom(firstSeed),
                        false,
                        x,
                        y,
                        z,
                        firstRadius,
                        yaw - QUARTER_TURN,
                        pitch,
                        step,
                        length);
                secondBranch = new CaveTunnel(
                        memory,
                        new SingleThreadRandom(secondSeed),
                        false,
                        x,
                        y,
                        z,
                        secondRadius,
                        yaw + QUARTER_TURN,
                        pitch,
                        step,
                        length);
                include(firstBranch);
                include(secondBranch);
                return;
            }
            if (!room && random.nextInt(4) == 0) continue;
            scratch.add(x, y, z, width, length - step);
            double reach = 16.0 + width * 2.0;
            lowX = Math.min(lowX, x - reach - 1);
            highX = Math.max(highX, x + reach + 1);
            lowZ = Math.min(lowZ, z - reach - 1);
            highZ = Math.max(highZ, z + reach + 1);
        }
        keep(scratch, memory);
    }

    private void keep(Scratch scratch, CaveMemory memory) {
        stepCount = scratch.count;
        stepsLeft = Arrays.copyOf(scratch.stepsLeft, stepCount);
        memory.keep(this, scratch.steps, stepCount * NUMBERS_PER_STEP);
    }

    private void include(CaveTunnel branch) {
        lowX = Math.min(lowX, branch.lowX);
        highX = Math.max(highX, branch.highX);
        lowZ = Math.min(lowZ, branch.lowZ);
        highZ = Math.max(highZ, branch.highZ);
    }
}
