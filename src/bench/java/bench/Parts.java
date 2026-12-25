package bench;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Locale;

/** What the game thread did in the slowest frames. Times include whatever a part calls. */
public final class Parts {
    private Parts() {}

    public static final boolean ON = Boolean.getBoolean("bench.parts");
    public static final int TICK = 0,
            PLAYER = 1,
            ENTITIES = 2,
            TILES = 3,
            WORLD = 4,
            SPAWN = 5,
            PROVIDER = 6,
            PENDING = 7,
            BLOCKS = 8,
            DISPLAY = 9,
            PARTICLES = 10,
            PICTURES = 11,
            LIGHT = 12,
            WINDOW = 13,
            SCENE = 14,
            HUD = 15,
            SOUND = 16,
            MESHES = 17,
            GC = 18,
            REST = 19,
            FIRST = 20,
            GLOW = 21,
            TOASTS = 22,
            DRAW = 23,
            PUBLISH = 24,
            TERRAIN = 25,
            ENTRY = 26;
    private static final String[] NAMES = {
        "tick",
        "player",
        "entities",
        "tiles",
        "world",
        "spawn",
        "provider",
        "pending",
        "blocks",
        "display",
        "particles",
        "pictures",
        "light",
        "window",
        "scene",
        "hud",
        "sound",
        "meshes",
        "gc",
        "rest",
        "first",
        "glow",
        "toasts",
        "draw",
        "publish",
        "terrain",
        "entry"
    };
    private static final int N = NAMES.length;
    private static final long[] since = new long[N], spent = new long[N];
    private static long[] log = new long[N << 17];
    private static long collected;

    public static void enter(int part) {
        if (ON) since[part] = System.nanoTime();
    }

    public static void leave(int part) {
        if (ON) spent[part] += System.nanoTime() - since[part];
    }

    private static final long[] sliced = new long[2];
    private static final Field[] SLICES = new Field[2];

    static {
        if (ON)
            try {
                var c = Class.forName("dev.kxnar.bta.pacing.TickSlicer");
                SLICES[0] = c.getField("total");
                SLICES[1] = c.getField("starts");
            } catch (ReflectiveOperationException e) {
            }
    }

    private static long slices(int i) {
        try {
            return SLICES[i] == null ? 0 : SLICES[i].getLong(null);
        } catch (IllegalAccessException e) {
            return 0;
        }
    }

    /** The frame with this number is over. */
    static void frame(int n) {
        if (!ON) return;
        long all = 0;
        for (var gc : ManagementFactory.getGarbageCollectorMXBeans()) all += gc.getCollectionTime();
        spent[GC] = (all - collected) * 1_000_000;
        // Of a tick, what is done between frames, and how much of it at once after its start.
        for (int i = 0; i < 2; i++) {
            long now = slices(i);
            spent[REST + i] = now - sliced[i];
            sliced[i] = now;
        }
        collected = all;
        if ((n + 1) * N > log.length) log = Arrays.copyOf(log, log.length * 2);
        System.arraycopy(spent, 0, log, n * N, N);
        Arrays.fill(spent, 0);
    }

    static void clear() {
        frame(0);
    }

    static void report(String name, long[] times, int n, int state) {
        if (!ON || n < 100) return;
        Integer[] order = new Integer[n];
        Arrays.setAll(order, i -> i);
        Arrays.sort(order, (a, b) -> Long.compare(times[b], times[a]));
        for (int i = 0; i < Math.min(n, 14); i++) {
            line(name, "#" + order[i], times, new Integer[] {order[i]}, 1);
            Sampler.report(name, state, order[i]);
        }
        line(name, "worst1%", times, order, Math.max(1, n / 100));
        line(name, "worst5%", times, order, Math.max(1, n / 20));
        line(name, "all", times, order, n);
        var ticks = Arrays.stream(order)
                .filter(i -> log[i * N] != 0)
                .sorted((a, b) -> Long.compare(log[b * N], log[a * N]))
                .toArray(Integer[]::new);
        if (ticks.length == 0) return;
        System.out.printf(
                Locale.ROOT,
                "BENCH parts %s ticks=%d p50=%.2f p95=%.2f max=%.2f%n",
                name,
                ticks.length,
                log[ticks[ticks.length / 2] * N] / 1e6,
                log[ticks[ticks.length / 20] * N] / 1e6,
                log[ticks[0] * N] / 1e6);
        line(name, "ticks", times, ticks, ticks.length);
    }

    private static void line(String name, String which, long[] times, Integer[] order, int k) {
        var out = new StringBuilder("BENCH parts " + name + " " + which);
        double total = 0;
        for (int i = 0; i < k; i++) total += times[order[i]];
        out.append(String.format(Locale.ROOT, " frame=%.2f", total / k / 1e6));
        if (k == 1) {
            double at = 0;
            for (int i = 0; i < order[0]; i++) at += times[i];
            out.append(String.format(Locale.ROOT, " at=%.2f", at / 1e9));
        }
        for (int p = 0; p < N; p++) {
            double sum = 0;
            for (int i = 0; i < k; i++) sum += log[order[i] * N + p];
            if (sum / k >= 10_000) out.append(String.format(Locale.ROOT, " %s=%.2f", NAMES[p], sum / k / 1e6));
        }
        System.out.println(out);
    }
}
