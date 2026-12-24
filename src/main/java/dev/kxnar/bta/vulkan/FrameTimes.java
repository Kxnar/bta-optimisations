package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static org.lwjgl.vulkan.VK13.*;

import java.util.LinkedHashMap;
import java.util.Map;
import org.lwjgl.system.MemoryStack;

/**
 * How long each part of a frame takes on the CPU and on the GPU, for the option vkProfile. The parts are the
 * sections of BTA's own profiler, which its frame time display shows as well.
 *
 * The GPU writes the time into a query whenever a section begins that draws something. The results are read when
 * its frame is done anyway, so measuring never waits for it.
 */
public final class FrameTimes {
    /** Queries per submission. Sections beyond that count towards the one before. */
    static final int QUERIES = 62;

    private static final class Section {
        long cpu, gpu, draws;
    }

    private static final Map<String, Section> sections = new LinkedHashMap<>();
    private static final Section none = new Section();
    private static Section current = none;
    private static long since, drawsBefore;

    /** The sections that this submission has queries for. */
    private final Section[] stamped = new Section[QUERIES];

    private int stamps;

    public static void enter(String name) {
        if (gpu.slot == null) return;
        long now = System.nanoTime(), drawn = OpenGlOnVulkan.draws - drawsBefore;
        current.cpu += now - since;
        current.draws += drawn;
        since = now;
        drawsBefore = OpenGlOnVulkan.draws;
        current = sections.computeIfAbsent(name, key -> new Section());

        // While the last frame is on its way there is none to write to.
        boolean recording = gpu.flight == null || !gpu.flight.pending();
        // Sections of the background only reach the GPU later, see DrawPipelines.finishBackground.
        if (OpenGlOnVulkan.pipe.isAside()) return;
        if (recording && gpu.slot.timestamps != 0) gpu.slot.times.stamp(current, drawn > 0);
    }

    private void stamp(Section section, boolean drawn) {
        if (stamps > 0 && !drawn) {
            // Nothing has been drawn since the last query, so it can serve this section.
            stamped[stamps - 1] = section;
            return;
        }
        if (stamps == QUERIES) return;
        OpenGlOnVulkan.pipe.stream.stamp(gpu.slot.timestamps, FRAME_QUERIES + stamps);
        stamped[stamps++] = section;
    }

    /** Adds up the results of a submission that is done. */
    void collect(MemoryStack stack, long pool) {
        if (stamps == 0) return;
        var ticks = stack.mallocLong(stamps + 1);
        check(vkGetQueryPoolResults(
                gpu.dev, pool, FRAME_QUERIES, stamps, ticks.slice(0, stamps), 8, VK_QUERY_RESULT_64_BIT));
        var end = stack.mallocLong(1);
        check(vkGetQueryPoolResults(gpu.dev, pool, 1, 1, end, 8, VK_QUERY_RESULT_64_BIT));
        ticks.put(stamps, end.get(0));
        for (int i = 0; i < stamps; i++) stamped[i].gpu += gpu.nanos(ticks.get(i), ticks.get(i + 1));
        stamps = 0;
    }

    static void report(long frames) {
        System.out.printf("Per frame, over %d frames:%n%-16s %8s %8s %8s%n", frames, "", "CPU ms", "GPU ms", "draws");
        sections.forEach((name, section) -> System.out.printf(
                "%-16s %8.3f %8.3f %8.1f%n",
                name, section.cpu / 1e6 / frames, section.gpu / 1e6 / frames, (double) section.draws / frames));
    }
}
