package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.VulkanDevice.*;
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
     * of that. So buffers that are both {@link #MAPPED} and {@link #LOCAL} do not come from a smaller heap than this.
     */
    private static final long MIN_HEAP_FOR_BOTH = 1L << 30;

    private static final boolean MAY_EXPORT = !Boolean.getBoolean("btaopt.disable.apart");
    private static final int MIN_EXPORTED_BYTES = 32 * MEGABYTE;

    private static final int ANY_USE = VK_BUFFER_USAGE_TRANSFER_SRC_BIT
            | VK_BUFFER_USAGE_TRANSFER_DST_BIT
            | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT
            | VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT
            | VK_BUFFER_USAGE_INDEX_BUFFER_BIT
            | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT
            | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;

    /** For each type of memory its properties, and the size of the heap that it comes from. */
    private final int[] properties;

    private final long[] heapSizes;

    GpuMemory(MemoryStack stack) {
        var info = VkPhysicalDeviceMemoryProperties.malloc(stack);
        vkGetPhysicalDeviceMemoryProperties(gpu.physical, info);
        properties = new int[info.memoryTypeCount()];
        heapSizes = new long[properties.length];
        for (int type = 0; type < properties.length; type++) {
            properties[type] = info.memoryTypes(type).propertyFlags();
            heapSizes[type] =
                    info.memoryHeaps(info.memoryTypes(type).heapIndex()).size();
        }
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

    /** A small buffer that the game writes once and the GPU reads once or more. */
    GpuBuffer createForDraws(int length) {
        return create(length, gpu.isDiscrete ? MAPPED : MAPPED | LOCAL, MAPPED);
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
            int type = findType(requirements.memoryTypeBits(), wanted, needed);
            long memory = allocate(stack, requirements.size(), type, isExportable);
            check(vkBindBufferMemory(gpu.device, id, memory, 0));
            boolean isMapped = (wanted & properties[type] & MAPPED) == MAPPED;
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
        int type = findType(requirements.memoryTypeBits(), LOCAL, LOCAL);
        return allocate(stack, requirements.size(), type, false);
    }

    // ---- Both.

    /** @param allowed bit n says whether the memory may have type n */
    private int findType(int allowed, int wanted, int needed) {
        boolean isBoth = wanted == (MAPPED | LOCAL);
        int best = findType(allowed, wanted);
        if (best >= 0 && !(isBoth && heapSizes[best] < MIN_HEAP_FOR_BOTH)) return best;
        int other = findType(allowed, needed);
        need(other >= 0, "the GPU has no suitable memory");
        return other;
    }

    private int findType(int allowed, int wanted) {
        for (int type = 0; type < properties.length; type++) {
            if ((allowed >> type & 1) != 0 && (properties[type] & wanted) == wanted) return type;
        }
        return -1;
    }

    private long allocate(MemoryStack stack, long size, int type, boolean isExportable) {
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
        check(vkAllocateMemory(gpu.device, info, null, out));
        return out.get(0);
    }
}
