package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.VulkanDevice.*;
import static btaoptimisations.vulkan.VulkanRenderer.submissions;
import static org.lwjgl.vulkan.VK13.*;

import java.nio.LongBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

/**
 * How long each part of a frame takes on the CPU and on the GPU, for the option vkProfile. The parts are the
 * sections of BTA's own profiler, which its frame time display shows as well.
 *
 * <p>The GPU writes the time into a query whenever a section begins that draws something. The results are read when
 * its submission is done anyway, so measuring never waits for it.
 */
public final class FrameTimes {
    /** Queries per submission for the start of sections. Those beyond that count towards the one before. */
    private static final int MAX_SECTIONS = 62;
    /** One more query, for the end of the submission. */
    private static final int END_QUERY = MAX_SECTIONS, QUERIES = MAX_SECTIONS + 1;

    private static final class Section {
        long cpuNanos, gpuNanos, draws;
    }

    private static final Map<String, Section> sections = new LinkedHashMap<>();
    private static final Section none = new Section();
    private static Section current = none;
    private static long sectionStart, drawsBefore;

    // ---- What the game is doing.

    /** The next section of the frame begins. */
    public static void enter(String name) {
        if (!submissions.isOpen()) return;
        long now = System.nanoTime(), drawn = VulkanRenderer.draws.count - drawsBefore;
        current.cpuNanos += now - sectionStart;
        current.draws += drawn;
        sectionStart = now;
        drawsBefore = VulkanRenderer.draws.count;
        current = sections.computeIfAbsent(name, key -> new Section());

        // While the last frame is on its way there is none to write to.
        boolean isRecording = submissions.submitter == null || !submissions.submitter.pending();
        // Sections of the background only reach the GPU later, see LateBackground.
        if (!isRecording || LateBackground.isAside()) return;
        var times = submissions.current().times;
        if (times != null) times.stamp(current, drawn > 0);
    }

    // ---- What the GPU is doing in one submission.

    /** VkQueryPool */
    private final long queries;
    /** The sections that have a query. */
    private final Section[] stamped = new Section[MAX_SECTIONS];

    private int stamps;

    FrameTimes(MemoryStack stack) {
        var info = VkQueryPoolCreateInfo.calloc(stack)
                .sType$Default()
                .queryType(VK_QUERY_TYPE_TIMESTAMP)
                .queryCount(QUERIES);
        var out = stack.mallocLong(1);
        check(vkCreateQueryPool(gpu.device, info, null, out));
        queries = out.get(0);
        gpu.whenClosed(() -> vkDestroyQueryPool(gpu.device, queries, null));
    }

    void begin(VkCommandBuffer commands) {
        vkCmdResetQueryPool(commands, queries, 0, QUERIES);
    }

    void end(VkCommandBuffer commands) {
        vkCmdWriteTimestamp(commands, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, queries, END_QUERY);
    }

    private void stamp(Section section, boolean hasDrawn) {
        if (stamps > 0 && !hasDrawn) {
            // Nothing has been drawn since the last query, so it can serve this section.
            stamped[stamps - 1] = section;
            return;
        }
        if (stamps == MAX_SECTIONS) return;
        VulkanRenderer.recorder.timestamp(queries, stamps);
        stamped[stamps++] = section;
    }

    /** Adds up the results. The GPU has to be done with the submission. */
    void collect() {
        if (stamps == 0) return;
        try (var stack = MemoryStack.stackPush()) {
            var ticks = stack.mallocLong(stamps + 1);
            read(ticks.slice(0, stamps), 0);
            read(ticks.slice(stamps, 1), END_QUERY);
            for (int i = 0; i < stamps; i++) {
                // The clock may have fewer than 64 bits and start again at 0. Cutting the difference to as many bits is
                // right even then: with 4 bits, from 14 to 3 it is -11, and its lowest 4 bits are 5.
                long passed = ticks.get(i + 1) - ticks.get(i) & gpu.clockMask;
                stamped[i].gpuNanos += Math.round((double) gpu.nanosPerTick * passed);
            }
        }
        stamps = 0;
    }

    private void read(LongBuffer to, int first) {
        check(vkGetQueryPoolResults(
                gpu.device, queries, first, to.remaining(), to, Long.BYTES, VK_QUERY_RESULT_64_BIT));
    }

    static void report(long frames) {
        System.out.printf("Per frame, over %d frames:%n%-16s %8s %8s %8s%n", frames, "", "CPU ms", "GPU ms", "draws");
        sections.forEach((name, section) -> System.out.printf(
                "%-16s %8.3f %8.3f %8.1f%n",
                name,
                section.cpuNanos / 1e6 / frames,
                section.gpuNanos / 1e6 / frames,
                (double) section.draws / frames));
    }
}
