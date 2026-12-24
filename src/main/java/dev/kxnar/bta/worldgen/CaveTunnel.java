package dev.kxnar.bta.worldgen;

import java.util.Arrays;
import net.minecraft.core.util.helper.MathHelper;

/**
 * One tunnel or round room, with the two branches that it may split into. Only the steps on which BTA could carve
 * are kept.
 *
 * The constructor takes the same steps as CavesLargeFeature.generateNode, with the same arithmetic and the same
 * random numbers. It leaves out only what BTA does with the column at hand.
 */
final class CaveTunnel {
    private static final float QUARTER_TURN = 1.5707964f;
    /** The numbers that are kept for a step: x, y, z and half the width. */
    static final int NUMBERS_PER_STEP = 4;

    /** The largest distance at which a step can still matter, without what the steps after it may add. */
    final double maxRadius;
    /** Rooms do not go anywhere. They end once they have been carved into a column. */
    final boolean room;
    /** Height divided by width. */
    final double flatten;

    /** {@link #NUMBERS_PER_STEP} for each step, beginning at {@link #base}. Other tunnels use the rest of the array. */
    double[] steps;

    int base, stepCount;
    /** For each step, how many more the tunnel could take after it. */
    byte[] stepsLeft;

    /** What this tunnel splits into at its end, or null. */
    CaveTunnel firstBranch, secondBranch;

    /** The columns whose centre is in here are the only ones that this tunnel or its branches can touch. */
    double lowX = 1e30, highX = -1e30, lowZ = 1e30, highZ = -1e30;

    /** Steps of the tunnel that this thread is working on. */
    private static final class Scratch {
        double[] steps = new double[256 * NUMBERS_PER_STEP];
        byte[] stepsLeft = new byte[256];
        int count;

        void add(double x, double y, double z, double width, int left) {
            if (count == stepsLeft.length) {
                steps = Arrays.copyOf(steps, steps.length * 2);
                stepsLeft = Arrays.copyOf(stepsLeft, count * 2);
            }
            int at = count * NUMBERS_PER_STEP;
            steps[at] = x;
            steps[at + 1] = y;
            steps[at + 2] = z;
            steps[at + 3] = width;
            stepsLeft[count++] = (byte) left;
        }
    }

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    /** A round room, which is what one step in the middle of a tunnel would carve. */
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

    /** @param step to begin with, out of {@code length} */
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
        this.room = room;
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
                // The branches need the scratch as well.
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
            // BTA does not carve every step either.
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
