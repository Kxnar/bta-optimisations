package fixture;

import static org.lwjgl.opengl.GL41.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Separate diagnostic launches only. Each sample spans both setup and submission
 * for one terrain pass. Delay consuming query results until the GPU is ready. */
public final class TerrainTimers {
    public static final boolean ENABLED = Boolean.getBoolean("fixture.renderProfile");
    private static final int RING = 128;
    private static final int[] ids = new int[RING * 2];
    private static final long[] elapsed = new long[RING];
    private static final int[] passes = new int[RING];
    private static final List<Long> cpu = new ArrayList<>(), gpu = new ArrayList<>();
    private static int sent, received, dropped, opaque, translucent;
    private static boolean active, running;
    private static long start;

    public static void start() {
        glGenQueries(ids);
        active = true;
    }

    public static void begin(boolean solid) {
        if (!active) return;
        collect(false);
        if (sent - received == RING) {
            dropped++;
            return;
        }
        running = true;
        int i = sent % RING;
        passes[i] = solid ? 0 : 1;
        glQueryCounter(ids[2 * i], GL_TIMESTAMP);
        start = System.nanoTime();
    }

    public static void end() {
        if (!running) return;
        int i = sent % RING;
        elapsed[i] = System.nanoTime() - start;
        glQueryCounter(ids[2 * i + 1], GL_TIMESTAMP);
        running = false;
        sent++;
    }

    private static void collect(boolean wait) {
        while (received < sent) {
            int i = received % RING;
            if (!wait && glGetQueryObjecti(ids[2 * i + 1], GL_QUERY_RESULT_AVAILABLE) == 0) break;
            long duration = glGetQueryObjectui64(ids[2 * i + 1], GL_QUERY_RESULT)
                    - glGetQueryObjectui64(ids[2 * i], GL_QUERY_RESULT);
            if (duration < 0) throw new AssertionError("nonmonotone GPU clock");
            if (passes[i] == 0) opaque++;
            else translucent++;
            cpu.add(elapsed[i]);
            gpu.add(duration);
            received++;
        }
    }

    private static String summary(List<Long> values) {
        Collections.sort(values);
        return values.stream().mapToLong(Long::longValue).sum() / values.size() + "/" + values.get(values.size() / 2)
                + "/" + values.get((values.size() * 99 + 99) / 100 - 1);
    }

    public static void finish() {
        active = false;
        collect(true);
        glDeleteQueries(ids);
        if (opaque == 0 || translucent == 0 || dropped != 0 || running)
            throw new AssertionError("terrain timer coverage");
        System.out.println("TERRAIN_TIMERS opaque=" + opaque + " translucent=" + translucent + " cpu_ns=" + summary(cpu)
                + " gpu_ns=" + summary(gpu));
    }
}
