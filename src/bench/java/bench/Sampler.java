package bench;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

/** Looks at what the game thread is doing while a frame takes long, and at who else uses the computer. */
final class Sampler {
    private Sampler() {}

    private static final boolean ON = Boolean.getBoolean("bench.stacks");
    /** It does nothing before a frame has taken this long, so it does not slow the others down. */
    private static final long LONG_FRAME = 8_000_000;

    private static final long BETWEEN_LOOKS = 500_000;
    private static final int DEPTH = 16;

    /** Our mod runs ticks on a second thread, in turns with the game thread. */
    private record Look(int step, int frame, StackTraceElement[] game, StackTraceElement[] tick) {
        /** Whether the game thread was waiting for a tick, so that this is what took the time. */
        boolean isInTick() {
            return tick != null
                    && Arrays.stream(game)
                            .limit(8)
                            .anyMatch(e -> e.getClassName().equals("btaoptimisations.pacing.TickSlicer"));
        }

        String describe() {
            return isInTick() ? "[tick] " + Sampler.describe(tick) : Sampler.describe(game);
        }
    }

    private static final List<Look> looks = Collections.synchronizedList(new ArrayList<>());
    private static volatile int step, frame;
    /** When the current frame began. 0 before the first. */
    private static volatile long frameStart;

    private static Thread game;

    /** A frame begins. */
    static void frame(int step, int frame, long now) {
        if (!ON) return;
        Sampler.step = step;
        Sampler.frame = frame;
        frameStart = now;
        if (game != null) return;
        game = Thread.currentThread();
        var thread = new Thread(Sampler::run, "Bench sampler");
        thread.setDaemon(true);
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    private static void run() {
        Thread tickThread = null;
        while (true) {
            LockSupport.parkNanos(BETWEEN_LOOKS);
            long start = frameStart;
            if (start == 0 || System.nanoTime() - start < LONG_FRAME) continue;
            if (tickThread == null) tickThread = find("BTA tick");
            var look =
                    new Look(step, frame, game.getStackTrace(), tickThread == null ? null : tickThread.getStackTrace());
            // Otherwise it may be of the frame after.
            if (frameStart == start) looks.add(look);
        }
    }

    private static Thread find(String name) {
        for (var thread : Thread.getAllStackTraces().keySet())
            if (thread.getName().equals(name)) return thread;
        return null;
    }

    private static String describe(StackTraceElement[] stack) {
        return String.join(
                " < ",
                Arrays.stream(stack)
                        .filter(e -> !e.getMethodName().contains("$mixinextras$")
                                && !e.getMethodName().contains("bench$")
                                && !e.getClassName().startsWith("bench."))
                        .limit(DEPTH)
                        .map(e -> e.getClassName().substring(e.getClassName().lastIndexOf('.') + 1) + "."
                                + e.getMethodName() + ":" + e.getLineNumber())
                        .toList());
    }

    /** What the game did in this frame, the most frequent first. */
    static void print(String name, int step, int frame) {
        if (!ON) return;
        var times = new LinkedHashMap<String, Integer>();
        int count = 0;
        synchronized (looks) {
            for (var look : looks)
                if (look.step == step && look.frame == frame) {
                    count++;
                    times.merge(look.describe(), 1, Integer::sum);
                }
        }
        if (count == 0) return;
        System.out.println("BENCH look " + name + " #" + frame + " looks=" + count);
        times.entrySet().stream()
                .sorted((a, b) -> b.getValue() - a.getValue())
                .limit(6)
                .forEach(entry -> System.out.println("BENCH look   " + entry.getValue() + " " + entry.getKey()));
    }

    static void clear() {
        looks.clear();
    }

    /**
     * Since the computer and the game started: hundredths of a second that all processors worked, that they worked for
     * this process, and how often it had to wait for memory from the disk. Only Linux says.
     */
    static long[] usage() {
        try {
            String[] all = Files.readAllLines(Path.of("/proc/stat")).get(0).split("\\s+");
            long busy = 0;
            // user nice system idle iowait irq softirq steal, after the name
            for (int i = 1; i <= 8; i++) if (i != 4 && i != 5) busy += Long.parseLong(all[i]);
            String self = Files.readString(Path.of("/proc/self/stat"));
            // The second field is the name of the program in brackets, which can have spaces in it.
            String[] own = self.substring(self.lastIndexOf(')') + 2).split(" ");
            return new long[] {busy, Long.parseLong(own[11]) + Long.parseLong(own[12]), Long.parseLong(own[9])};
        } catch (Exception notLinux) {
            return new long[3];
        }
    }
}
