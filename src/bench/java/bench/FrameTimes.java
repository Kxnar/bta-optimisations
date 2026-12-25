package bench;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

/** How long each frame of a step took, and how much of the world was missing in it. */
final class FrameTimes {
    private static final double MILLIS = 1e6;
    /** Longer frames than this are late on a screen with 60 or 30 pictures per second. */
    private static final long LATE_AT_60 = 16_666_667, LATE_AT_30 = 33_333_333;

    private final int step;
    final long start = System.nanoTime();
    private long last = start;
    private long[] lengths = new long[1 << 18];
    private int count;

    private double missingShares;
    private int looks;

    private final GameThread threadAtStart = GameThread.now();
    private final long[] usageAtStart = Sampler.usage();

    FrameTimes(int step) {
        this.step = step;
    }

    void add(long now) {
        if (count == lengths.length) lengths = Arrays.copyOf(lengths, 2 * count);
        lengths[count++] = now - last;
        last = now;
    }

    int count() {
        return count;
    }

    double seconds(long now) {
        return (now - start) / 1e9;
    }

    /** Writes down which share of the sections in range has not been drawn yet. */
    void addHoles(double share) {
        missingShares += share;
        looks++;
    }

    void print(String name, long now) {
        var thread = GameThread.now();
        long[] usage = Sampler.usage();
        long[] sorted = Arrays.copyOf(lengths, count);
        Arrays.sort(sorted);
        double seconds = seconds(now);

        int late60 = 0, late30 = 0;
        long nanosInLate = 0;
        for (long length : sorted) {
            if (length > LATE_AT_60) {
                late60++;
                nanosInLate += length;
            }
            if (length > LATE_AT_30) late30++;
        }
        long busyElsewhere = usage[0] - usageAtStart[0] - (usage[1] - usageAtStart[1]);

        var line = new StringBuilder("BENCH ").append(name);
        add(line, " fps=%.1f", count / seconds);
        add(line, " low1=%.1f", fpsOfWorst(sorted, 100));
        add(line, " low5=%.1f", fpsOfWorst(sorted, 20));
        add(line, " p50=%.3f", sorted[count / 2] / MILLIS);
        add(line, " p95=%.3f", sorted[(int) (count * 0.95)] / MILLIS);
        add(line, " p99=%.3f", sorted[(int) (count * 0.99)] / MILLIS);
        add(line, " max=%.1f", sorted[count - 1] / MILLIS);
        add(line, " over16=%d", late60);
        add(line, " over33=%d", late30);
        add(line, " late=%.1f%%", 100 * nanosInLate / 1e9 / seconds);
        // Of the time, how much the game thread ran, and how much it could have run but did not get a processor.
        add(line, " cpu=%.0f%%", 100 * (thread.ran - threadAtStart.ran) / 1e9 / seconds);
        add(line, " queued=%.0f%%", 100 * (thread.queued - threadAtStart.queued) / 1e9 / seconds);
        // Processors that other programs used.
        add(line, " others=%.1f", busyElsewhere / 100. / seconds);
        add(line, " faults=%d", usage[2] - usageAtStart[2]);
        add(line, " n=%d", count);
        add(line, " s=%.2f", seconds);
        add(line, " holes=%.4f", looks == 0 ? 0 : missingShares / looks);
        System.out.println(line);
        Parts.print(name, lengths, count, step);
    }

    private static void add(StringBuilder line, String format, Object value) {
        line.append(String.format(Locale.ROOT, format, value));
    }

    /** The mean of the slowest frames, one in so many, as frames per second. */
    private static double fpsOfWorst(long[] sorted, int oneIn) {
        int worst = Math.max(1, sorted.length / oneIn);
        long nanos = 0;
        for (int i = sorted.length - worst; i < sorted.length; i++) nanos += sorted[i];
        return 1e9 * worst / nanos;
    }

    /** Nanoseconds that this thread has run, and has waited for a processor. Only Linux says. */
    private record GameThread(long ran, long queued) {
        static GameThread now() {
            try {
                String[] numbers = Files.readString(Path.of("/proc/thread-self/schedstat"))
                        .trim()
                        .split(" ");
                return new GameThread(Long.parseLong(numbers[0]), Long.parseLong(numbers[1]));
            } catch (Exception notLinux) {
                return new GameThread(0, 0);
            }
        }
    }
}
