package bench;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

/** Looks at what the game thread is doing while a frame takes long, and at who else uses the machine. */
final class Sampler {
    private Sampler() {}

    static final boolean ON = Boolean.getBoolean("bench.stacks");
    /** Nothing is looked at before a frame has taken this long, so the others stay as they are. */
    private static final long AFTER = Long.getLong("bench.stacksAfterMicros", 8000) * 1000;

    private record Look(int state, int frame, long at, StackTraceElement[] game, StackTraceElement[] tick, int mhz) {}

    private static final List<Look> looks = Collections.synchronizedList(new ArrayList<>());
    private static volatile int state, frame;
    private static volatile long since;
    private static Thread game;
    private static Path clock;

    static void frame(int s, int n, long now) {
        if (!ON) return;
        state = s;
        frame = n;
        since = now;
        if (game != null) return;
        game = Thread.currentThread();
        try (var all = Files.newDirectoryStream(Path.of("/sys/class/hwmon"))) {
            for (var d : all)
                if (Files.readString(d.resolve("name")).trim().equals("amdgpu")
                        && Files.exists(d.resolve("freq1_input"))) clock = d.resolve("freq1_input");
        } catch (Exception none) {
            /* another kind of graphics */
        }
        var thread = new Thread(Sampler::run, "Bench sampler");
        thread.setDaemon(true);
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    private static void run() {
        Thread tick = null;
        for (; ; ) {
            LockSupport.parkNanos(500_000);
            long began = since, now = System.nanoTime();
            if (began == 0 || now - began < AFTER) continue;
            if (tick == null)
                for (var thread : Thread.getAllStackTraces().keySet())
                    if (thread.getName().equals("BTA tick")) tick = thread;
            int s = state, n = frame, mhz = 0;
            var stack = game.getStackTrace();
            var other = tick == null ? null : tick.getStackTrace();
            if (since != began) continue;
            try {
                if (clock != null)
                    mhz = (int) (Long.parseLong(Files.readString(clock).trim()) / 1000000);
            } catch (Exception e) {
                clock = null;
            }
            looks.add(new Look(s, n, now - began, stack, other, mhz));
        }
    }

    private static String text(StackTraceElement[] stack) {
        var out = new StringBuilder();
        int k = 0;
        for (var e : stack) {
            String c = e.getClassName();
            if (e.getMethodName().contains("$mixinextras$")
                    || e.getMethodName().contains("bench$")
                    || c.startsWith("bench.")) continue;
            if (k++ == 16) break;
            out.append(k == 1 ? "" : " < ")
                    .append(c.substring(c.lastIndexOf('.') + 1))
                    .append('.')
                    .append(e.getMethodName())
                    .append(':')
                    .append(e.getLineNumber());
        }
        return out.toString();
    }

    /** What this frame did, most frequent first. */
    static void report(String name, int s, int n) {
        if (!ON) return;
        var seen = new LinkedHashMap<String, Integer>();
        int all = 0;
        var mhz = new ArrayList<Integer>();
        synchronized (looks) {
            for (var l : looks)
                if (l.state == s && l.frame == n) {
                    all++;
                    mhz.add(l.mhz);
                    var stack = l.game;
                    // While it lends its turn to a tick, that is what counts.
                    boolean lent = l.tick != null
                            && Arrays.stream(stack)
                                    .limit(8)
                                    .anyMatch(e -> e.getClassName().equals("dev.kxnar.bta.pacing.TickSlicer")
                                            && e.getMethodName().equals("lend"));
                    seen.merge((lent ? "[tick] " : "") + text(lent ? l.tick : stack), 1, Integer::sum);
                }
        }
        if (all == 0) return;
        System.out.println("BENCH look " + name + " #" + n + " looks=" + all + " gpu_mhz=" + mhz);
        seen.entrySet().stream()
                .sorted((a, b) -> b.getValue() - a.getValue())
                .limit(6)
                .forEach(entry -> System.out.println("BENCH look   " + entry.getValue() + " " + entry.getKey()));
    }

    static void clear() {
        looks.clear();
    }

    /** Ticks of processor time used by everybody, and by this process, and its page faults that had to read from swap or disk. */
    static long[] usage() {
        try {
            String[] all =
                    Files.readAllLines(Path.of("/proc/stat")).get(0).trim().split("\\s+");
            long busy = 0;
            for (int i = 1; i <= 8; i++) if (i != 4 && i != 5) busy += Long.parseLong(all[i]);
            String self = Files.readString(Path.of("/proc/self/stat"));
            String[] mine = self.substring(self.lastIndexOf(')') + 2).split(" ");
            return new long[] {busy, Long.parseLong(mine[11]) + Long.parseLong(mine[12]), Long.parseLong(mine[9])};
        } catch (Exception elsewhere) {
            return new long[3];
        }
    }
}
