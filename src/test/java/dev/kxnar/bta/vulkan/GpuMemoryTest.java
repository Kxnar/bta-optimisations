package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.GpuMemory.MEGABYTE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.lwjgl.vulkan.VK10.*;

import org.junit.jupiter.api.Test;

class GpuMemoryTest {
    private static final int LOCAL = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
    private static final int MAPPED = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
    private static final int BOTH = LOCAL | MAPPED;
    private static final long GIGABYTE = 1L << 30;

    private final GpuMemory.Types card = new GpuMemory.Types(
            new int[] {LOCAL, MAPPED, BOTH}, new long[] {8 * GIGABYTE, 8 * GIGABYTE, 214 * MEGABYTE});

    @Test
    void usesTheSmallLocalHeapForDrawsButNotMeshesOrUploads() {
        assertEquals(2, card.find(7, BOTH, MAPPED, MEGABYTE / 2));
        assertEquals(1, card.systemMemory(7));
        assertEquals(1, card.find(7, BOTH, MAPPED, 3 * MEGABYTE));
        assertEquals(0, card.find(7, BOTH, LOCAL, 64 * MEGABYTE));
        assertEquals(1, card.find(7, MAPPED, MAPPED, 32 * MEGABYTE));
    }

    @Test
    void respectsTheBuffersAllowedTypesAndRequiresCoherence() {
        assertEquals(1, card.find(3, BOTH, MAPPED, MEGABYTE));
        assertEquals(-1, card.systemMemory(5));
        assertThrows(IllegalStateException.class, () -> card.find(1, BOTH, MAPPED, MEGABYTE));
        var noncoherent = new GpuMemory.Types(
                new int[] {LOCAL | VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT, MAPPED}, new long[] {GIGABYTE, GIGABYTE});
        assertEquals(1, noncoherent.find(3, BOTH, MAPPED, MEGABYTE));
    }

    @Test
    void copesWithLocalMemoryFirstAndUnifiedMemory() {
        var small = new GpuMemory.Types(new int[] {BOTH, MAPPED}, new long[] {16 * MEGABYTE, GIGABYTE});
        assertEquals(1, small.find(3, BOTH, MAPPED, MEGABYTE));
        assertEquals(0, small.find(1, BOTH, MAPPED, MEGABYTE));
        var shared = new GpuMemory.Types(new int[] {BOTH}, new long[] {4 * GIGABYTE});
        assertEquals(0, shared.find(1, BOTH, MAPPED, 4 * MEGABYTE));
        assertEquals(0, shared.find(1, BOTH, LOCAL, 128 * MEGABYTE));
        assertEquals(-1, shared.systemMemory(1));
    }
}
