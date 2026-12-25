package bench;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.stream.IntStream;

/**
 * What the game thread did in the slowest frames. The mixins in PartTimers call {@link #enter} and {@link #leave}. The
 * time of a part includes that of the parts inside of it.
 */
public final class Parts {
    private Parts() {}

    public enum Part {
        TICK,
        ENTITIES,
        TILES,
        WORLD,
        SPAWN,
        PENDING,
        BLOCKS,
        DISPLAY,
        PARTICLES,
        PICTURES,
        LIGHT,
        WINDOW,
        DRAW,
        SCENE,
        HUD,
        TOASTS,
        GLOW,
        SOUND,
        MESHES,
        /** The rest are parts of our mod: the slices of a tick, new columns, and drawing blocks with Vulkan. */
        SLICE,
        PUBLISH,
        TERRAIN,
        /** Garbage collection, which can happen in any other part. */
        GC
    }

    public static final boolean ON = Boolean.getBoolean("bench.parts");
    private static final int COUNT = Part.values().length;
    /** How many of the slowest frames get a line of their own. */
    private static final int WORST_FRAMES = 14;

    private static final long[] enteredAt = new long[COUNT], spent = new long[COUNT];
    /** The nanoseconds in each part, for one frame after the other. */
    private static long[] log = new long[COUNT << 17];

    private static long collectedBefore;

    public static void enter(Part part) {
        if (ON) enteredAt[part.ordinal()] = System.nanoTime();
    }

    public static void leave(Part part) {
        if (ON) spent[part.ordinal()] += System.nanoTime() - enteredAt[part.ordinal()];
    }

    /** The frame with this number is over. */
    static void frame(int number) {
        if (!ON) return;
        long collected = 0;
        for (var collector : ManagementFactory.getGarbageCollectorMXBeans()) collected += collector.getCollectionTime();
        spent[Part.GC.ordinal()] = (collected - collectedBefore) * 1_000_000;
        collectedBefore = collected;
        if ((number + 1) * COUNT > log.length) log = Arrays.copyOf(log, log.length * 2);
        System.arraycopy(spent, 0, log, number * COUNT, COUNT);
        Arrays.fill(spent, 0);
    }

    static void clear() {
        frame(0);
    }

    private static long spent(int frame, Part part) {
        return log[frame * COUNT + part.ordinal()];
    }

    static void print(String name, long[] lengths, int count, int step) {
        if (!ON || count < 100) return;
        int[] slowestFirst = sorted(count, Comparator.comparingLong(frame -> -lengths[frame]));
        for (int i = 0; i < Math.min(count, WORST_FRAMES); i++) {
            int frame = slowestFirst[i];
            printMean(name, "#" + frame, lengths, new int[] {frame});
            Sampler.print(name, step, frame);
        }
        printMean(name, "worst1%", lengths, Arrays.copyOf(slowestFirst, Math.max(1, count / 100)));
        printMean(name, "worst5%", lengths, Arrays.copyOf(slowestFirst, Math.max(1, count / 20)));
        printMean(name, "all", lengths, slowestFirst);
        int[] withTick =
                IntStream.of(slowestFirst).filter(i -> spent(i, Part.TICK) > 0).toArray();
        if (withTick.length > 0) printMean(name, "with a tick", lengths, withTick);
    }

    private static int[] sorted(int count, Comparator<Integer> order) {
        return IntStream.range(0, count)
                .boxed()
                .sorted(order)
                .mapToInt(Integer::intValue)
                .toArray();
    }

    /** How long these frames took on average, and each part that took more than 0.01 ms. */
    private static void printMean(String name, String which, long[] lengths, int[] frames) {
        var line = new StringBuilder("BENCH parts " + name + " " + which);
        double nanos = 0;
        for (int frame : frames) nanos += lengths[frame];
        line.append(String.format(Locale.ROOT, " frame=%.2f", nanos / frames.length / 1e6));
        for (var part : Part.values()) {
            double inPart = 0;
            for (int frame : frames) inPart += spent(frame, part);
            double millis = inPart / frames.length / 1e6;
            if (millis >= 0.01)
                line.append(String.format(Locale.ROOT, " %s=%.2f", part.name().toLowerCase(Locale.ROOT), millis));
        }
        System.out.println(line);
    }
}
