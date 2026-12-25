package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.VulkanDevice.*;
import static btaoptimisations.vulkan.VulkanRenderer.submissions;
import static org.lwjgl.vulkan.VK13.*;

import org.lwjgl.vulkan.VkBufferCopy;

/**
 * Copies between buffers on the GPU, recorded together. Each group needs a barrier before and after it. With one
 * pair per section of terrain, the GPU would do them one at a time.
 */
final class BufferCopies {
    private static final int MAX_REGIONS = 512;
    private static final VkBufferCopy.Buffer regions = VkBufferCopy.calloc(MAX_REGIONS);
    /** All that wait have the same source and destination. */
    private static long source, destination;

    private BufferCopies() {}

    static void add(long from, long to, long fromOffset, long toOffset, long bytes) {
        boolean canJoin = regions.position() < MAX_REGIONS && from == source && to == destination;
        if (regions.position() > 0 && !canJoin) finish();
        source = from;
        destination = to;
        regions.get().set(fromOffset, toOffset, bytes);
        if (RenderPasses.isOpen()) finish();
    }

    /** Records what waits. Anything that may need the results has to call this first. */
    static void finish() {
        if (regions.position() == 0) return;
        regions.flip();
        Barriers.buffers();
        vkCmdCopyBuffer(submissions.commands(), source, destination, regions);
        Barriers.buffers();
        regions.clear();
    }
}
