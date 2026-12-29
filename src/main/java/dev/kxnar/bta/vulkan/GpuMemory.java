package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static org.lwjgl.vulkan.VK13.*;

import java.nio.ByteBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkExportMemoryAllocateInfo;
import org.lwjgl.vulkan.VkExternalMemoryBufferCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;

/** Allocates memory for buffers and images. Any thread may use this. */
final class GpuMemory {
    static final int MEGABYTE = 1 << 20;

    /** The game can read and write this. */
    private static final int MAPPED = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
    /** The GPU's own. */
    private static final int LOCAL = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;

    /**
     * Without "resizable BAR", the game can only reach 256 MB of the memory of a graphics card, and drivers need some
     * of that. Keep large meshes out of this small heap. The draw lists are small enough to share it even with four
     * submissions in flight.
     */
    private static final long MIN_HEAP_FOR_BOTH = 1L << 30;

    private static final int MAX_SMALL_DRAW_BUFFER = 2 * MEGABYTE;

    private static final boolean MAY_EXPORT = !Boolean.getBoolean("btaopt.disable.apart");
    private static final int MIN_EXPORTED_BYTES = 32 * MEGABYTE;

    private static final int ANY_USE = VK_BUFFER_USAGE_TRANSFER_SRC_BIT
            | VK_BUFFER_USAGE_TRANSFER_DST_BIT
            | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT
            | VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT
            | VK_BUFFER_USAGE_INDEX_BUFFER_BIT
            | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT
            | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;

    private final Types types;

    GpuMemory(MemoryStack stack) {
        var info = VkPhysicalDeviceMemoryProperties.malloc(stack);
        vkGetPhysicalDeviceMemoryProperties(gpu.physical, info);
        int[] properties = new int[info.memoryTypeCount()];
        long[] heapSizes = new long[properties.length];
        for (int type = 0; type < properties.length; type++) {
            properties[type] = info.memoryTypes(type).propertyFlags();
            heapSizes[type] =
                    info.memoryHeaps(info.memoryTypes(type).heapIndex()).size();
        }
        types = new Types(properties, heapSizes);
    }

    // ---- Buffers.

    /** A buffer that the GPU copies to and reads often. */
    GpuBuffer createLocal(int length) {
        return create(length, LOCAL, LOCAL);
    }

    /** A buffer that the game writes or reads. */
    GpuBuffer createMapped(int length) {
        return create(length, MAPPED, MAPPED);
    }

    /** A buffer in the GPU's own memory, which the game can write to if possible. */
    GpuBuffer createLocalAndMapped(int length) {
        return create(length, MAPPED | LOCAL, LOCAL);
    }

    /**
     * The GPU both reads and changes the draw lists. Keeping them in video memory avoids a trip across the bus
     * for the visibility shader's atomic operations.
     */
    GpuBuffer createForDraws(int length) {
        return create(length, MAPPED | LOCAL, MAPPED);
    }

    private GpuBuffer create(int length, int wanted, int needed) {
        // With Mesa, all memory that no other process can see shares one lock with the queue. The kernel holds that
        // lock while it clears the memory of a new buffer, and submissions have to wait. Memory that could be exported
        // to another process has a lock of its own. Nothing here ever exports it.
        boolean isExportable = MAY_EXPORT && gpu.isRadv && !gpu.isDiscrete && length >= MIN_EXPORTED_BYTES;
        try (var stack = MemoryStack.stackPush()) {
            var info = VkBufferCreateInfo.calloc(stack)
                    .sType$Default()
                    .size(length)
                    .usage(ANY_USE);
            if (isExportable) {
                var external = VkExternalMemoryBufferCreateInfo.calloc(stack)
                        .sType$Default()
                        .handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT);
                info.pNext(external.address());
            }
            var out = stack.mallocLong(1);
            check(vkCreateBuffer(gpu.device, info, null, out));
            long id = out.get(0);

            var requirements = VkMemoryRequirements.malloc(stack);
            vkGetBufferMemoryRequirements(gpu.device, id, requirements);
            int allowed = requirements.memoryTypeBits();
            boolean forDraws = wanted == (MAPPED | LOCAL) && needed == MAPPED;
            int fallback = forDraws ? types.systemMemory(allowed) : -1;
            int type = types.find(allowed, wanted, needed, requirements.size());
            long memory = allocate(stack, requirements.size(), type, isExportable, fallback);
            check(vkBindBufferMemory(gpu.device, id, memory, 0));
            boolean isMapped = (wanted & types.properties[type] & MAPPED) == MAPPED;
            return new GpuBuffer(id, length, memory, isMapped ? map(stack, memory, length) : null);
        }
    }

    private ByteBuffer map(MemoryStack stack, long memory, int length) {
        var out = stack.mallocPointer(1);
        check(vkMapMemory(gpu.device, memory, 0, length, 0, out));
        return MemoryUtil.memByteBuffer(out.get(0), length);
    }

    // ---- Images.

    /** Returns the VkDeviceMemory for an image. */
    long allocateForImage(MemoryStack stack, VkMemoryRequirements requirements) {
        int type = types.find(requirements.memoryTypeBits(), LOCAL, LOCAL, requirements.size());
        return allocate(stack, requirements.size(), type, false, -1);
    }

    // ---- Both.

    /** For each memory type, its flags and the size of its heap. Bit n of allowed stands for type n. */
    record Types(int[] properties, long[] heapSizes) {
        int systemMemory(int allowed) {
            return first(allowed, MAPPED, LOCAL);
        }

        int find(int allowed, int wanted, int needed, long bytes) {
            int best = first(allowed, wanted, 0);
            if (best >= 0) {
                long heap = heapSizes[best];
                if (wanted != (MAPPED | LOCAL) || heap >= MIN_HEAP_FOR_BOTH) return best;
                if (needed == MAPPED) {
                    // A draw buffer and its replacement can coexist for each of four submissions.
                    if (bytes <= Math.min(MAX_SMALL_DRAW_BUFFER, heap / 32)) return best;
                    int system = systemMemory(allowed);
                    if (system >= 0) return system;
                }
            }
            int other = first(allowed, needed, 0);
            need(other >= 0, "the GPU has no suitable memory");
            return other;
        }

        private int first(int allowed, int wanted, int excluded) {
            for (int type = 0; type < properties.length; type++) {
                if ((allowed >> type & 1) != 0 && (properties[type] & (wanted | excluded)) == wanted) return type;
            }
            return -1;
        }
    }

    private long allocate(MemoryStack stack, long size, int type, boolean isExportable, int fallback) {
        var info = VkMemoryAllocateInfo.calloc(stack)
                .sType$Default()
                .allocationSize(size)
                .memoryTypeIndex(type);
        if (isExportable) {
            var export = VkExportMemoryAllocateInfo.calloc(stack)
                    .sType$Default()
                    .handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT);
            info.pNext(export.address());
        }
        var out = stack.mallocLong(1);
        int result = vkAllocateMemory(gpu.device, info, null, out);
        // Another program may already be using the small host-visible heap. System memory still works for draws.
        if (result == VK_ERROR_OUT_OF_DEVICE_MEMORY && fallback >= 0 && fallback != type) {
            result = vkAllocateMemory(gpu.device, info.memoryTypeIndex(fallback), null, out);
        }
        check(result);
        return out.get(0);
    }
}
