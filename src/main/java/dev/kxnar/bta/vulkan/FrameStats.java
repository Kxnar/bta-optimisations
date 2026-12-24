package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static org.lwjgl.vulkan.VK13.*;

import dev.kxnar.bta.mesh.MeshScheduler;
import java.util.Arrays;
import org.lwjgl.system.MemoryStack;

/** A diagnostic query stream per fenced submission. The CPU never blocks
 * for query availability and stage boundaries never close a render pass. */
public final class FrameStats {
    public static final int SETUP = 0,
            SKY = 1,
            VISIBILITY = 2,
            REBUILD = 3,
            OPAQUE = 4,
            ENTITIES = 5,
            TILES = 6,
            PARTICLES = 7,
            OUTLINE = 8,
            WATER = 9,
            WEATHER = 10,
            HAND = 11,
            POST = 12,
            OVERLAY = 13,
            PACE = 14,
            HUD = 15,
            SCREEN = 16,
            UPDATE = 17,
            TICKS = 18,
            AUDIO = 19,
            POLL = 20,
            LIGHT = 21,
            EVENTS = 22,
            KEYS = 23,
            MOUSE = 24,
            DRIVER = 25;
    private static final String[] NAMES = {
        "setup",
        "sky",
        "visibility",
        "rebuild",
        "opaque",
        "entities",
        "tiles",
        "particles",
        "outline",
        "water",
        "weather",
        "hand",
        "post",
        "overlay",
        "pace",
        "hud",
        "screen",
        "update",
        "ticks",
        "audio",
        "poll",
        "light",
        "events",
        "keys",
        "mouse",
        "driver"
    };
    static final int LIMIT = 48;
    private static long start, meshBase, nextInput, sampled;

    public static void input() {
        nextInput = System.nanoTime();
    }

    static void presented(long time) {
        if (active != 0 && sampled != 0) {
            Window window = windows[active];
            long ns = time - sampled;
            window.input += ns;
            if (window.n < window.ages.length) window.ages[window.n++] = ns;
            window.samples++;
            sampled = 0;
        }
    }

    private static final long[] frame = new long[NAMES.length];

    private static final class Slow {
        int count;
        long waitMesh;
        final long[] total = new long[NAMES.length];

        void add(long start, long mesh) {
            if (System.nanoTime() - start < 8_000_000L) return;
            count++;
            waitMesh += mesh;
            for (int i = 0; i < total.length; i++) total[i] += frame[i];
        }
    }

    private static final class Window {
        final Slow slow = new Slow();
        long frames, device, wait, acquire, submit, present, primitives, fonts, input, samples;
        int n;
        final long[] ages = new long[PROFILE ? 16384 : 0];
        final long[] cpu = new long[NAMES.length], gpuNs = new long[NAMES.length], draws = new long[NAMES.length];
    }

    private static final Window[] windows = {new Window(), new Window(), new Window()};
    private static int request = Integer.getInteger("btaopt.vkProfileWindow", 0), active, last = -1;
    private static long begin, drawBase, waitBase, acquireBase, submitBase, presentBase;
    final int[] stamps = new int[LIMIT];
    int count, bucket;

    public static void window(int i) {
        request = i;
    }

    private static final String AB = System.getProperty("btaopt.ab", "");
    private static int turn;
    private static boolean alternate;
    /** For comparisons within one run. True in every other group of frames, which is counted in the second window. */
    static boolean without(String name) {
        return alternate && AB.equals(name);
    }

    public static boolean other(String name) {
        return VulkanDevice.PROFILE && without(name);
    }

    public static void mark(int stage) {
        if (!PROFILE) return;
        if (gpu.flight != null && gpu.flight.pending()) return;
        if (stage == SETUP) {
            active = request;
            if (!AB.isEmpty()) {
                alternate = active == 1 && (turn++ >> 4 & 1) != 0;
                active = active == 1 ? alternate ? 2 : 1 : 0;
            }
            last = -1;
            if (active != 0) {
                sampled = nextInput;
                start = System.nanoTime();
                meshBase = MeshScheduler.editNanos();
                Arrays.fill(frame, 0);
                waitBase = gpu.waitNs;
                acquireBase = gpu.acquireNs;
                submitBase = gpu.submitNs;
                presentBase = gpu.presentNs;
            }
        }
        if (active == 0) return;
        long now = System.nanoTime();
        if (last >= 0) {
            var window = windows[active];
            window.cpu[last] += now - begin;
            frame[last] += now - begin;
            window.draws[last] += OpenGlOnVulkan.draws - drawBase;
        }
        var slot = gpu.slot;
        FrameStats log = slot.stats;
        if (slot.timestamps != 0 && log.count < LIMIT) {
            log.bucket = active;
            OpenGlOnVulkan.pipe.stream.stamp(slot.timestamps, 2 + log.count);
            log.stamps[log.count++] = stage;
        }
        last = stage;
        begin = now;
        drawBase = OpenGlOnVulkan.draws;
    }

    static void issued(String shader, int commands) {
        if (active == 0) return;
        if (shader.equals("font")) windows[active].fonts++;
        windows[active].primitives += commands;
    }

    static void finish() {
        if (active == 0) return;
        var window = windows[active];
        window.frames++;
        window.slow.add(start, MeshScheduler.editNanos() - meshBase);
        window.wait += gpu.waitNs - waitBase;
        window.acquire += gpu.acquireNs - acquireBase;
        window.submit += gpu.submitNs - submitBase;
        window.present += gpu.presentNs - presentBase;
        active = 0;
    }

    void resolve(MemoryStack stack, long pool, long duration) {
        if (count == 0) return;
        var ticks = stack.mallocLong(count);
        check(vkGetQueryPoolResults(gpu.dev, pool, 2, count, ticks, 8, VK_QUERY_RESULT_64_BIT));
        var window = windows[bucket];
        window.device += duration;
        for (int i = 1; i < count; i++) {
            int phase = stamps[i - 1];
            if (phase >= 0)
                window.gpuNs[phase] +=
                        Math.round((double) gpu.nsPerTick * ((ticks.get(i) - ticks.get(i - 1)) & gpu.timeMask));
        }
        count = 0;
    }

    static void report() {
        for (int i = 1; i <= 2; i++) {
            var window = windows[i];
            if (window.frames == 0) continue;
            System.out.println("FRAME_WINDOW phase=" + i + " frames=" + window.frames + " gpu_ns=" + window.device
                    + " wait_ns="
                    + window.wait + " acquire_ns=" + window.acquire + " submit_ns=" + window.submit + " present_ns="
                    + window.present + " indirect_entries=" + window.primitives + " fonts=" + window.fonts);
            if (window.n > 0) {
                Arrays.sort(window.ages, 0, window.n);
                System.out.println("FRAME_LATENCY phase=" + i + " samples=" + window.samples + " input_present_ns="
                        + window.input + " p99_ns="
                        + (window.samples == window.n ? window.ages[(window.n * 99 + 99) / 100 - 1] : -1));
            }
            System.out.println(
                    "FRAME_SLOW phase=" + i + " count=" + window.slow.count + " mesh_wait_ns=" + window.slow.waitMesh);
            for (int j = 0; j < NAMES.length; j++)
                System.out.println(
                        "FRAME_PASS phase=" + i + " stage=" + NAMES[j] + " draws=" + window.draws[j] + " cpu_ns="
                                + window.cpu[j] + " gpu_ns=" + window.gpuNs[j] + " slow_ns=" + window.slow.total[j]);
        }
    }
}
