package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.VulkanDevice.gpu;
import static org.lwjgl.vulkan.VK13.*;

import java.nio.ByteBuffer;

/** A buffer on the GPU. {@link GpuMemory} makes them. */
final class GpuBuffer {
    /** VkBuffer */
    final long id;
    /** In bytes. */
    final int length;
    /** Its content, or null if only the GPU can reach that. */
    final ByteBuffer mapped;

    /** VkDeviceMemory */
    private final long memory;

    GpuBuffer(long id, int length, long memory, ByteBuffer mapped) {
        this.id = id;
        this.length = length;
        this.memory = memory;
        this.mapped = mapped;
    }

    /** No submission may be using it any more, see {@link Submissions#whenDone}. */
    void free() {
        if (mapped != null) vkUnmapMemory(gpu.device, memory);
        vkDestroyBuffer(gpu.device, id, null);
        vkFreeMemory(gpu.device, memory, null);
    }
}
