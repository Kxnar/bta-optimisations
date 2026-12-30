package dev.kxnar.bta.vulkan;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkExtensionProperties;

class VulkanSupportTest {
    @Test
    void largeDeviceExtensionListFitsEvenIfAnotherModAlreadyUsesTheStack() throws ReflectiveOperationException {
        try (var caller = MemoryStack.stackPush()) {
            var data = caller.ints(42);
            if (caller.getPointer() > 65536) caller.malloc(caller.getPointer() - 65536);
            int remaining = caller.getPointer();
            int extensions = 300;
            assertTrue(extensions * VkExtensionProperties.SIZEOF > remaining);
            assertNull(VulkanSupport.withProbeStack(() -> {
                try (var probe = MemoryStack.stackPush()) {
                    assertNotSame(caller, probe);
                    VkExtensionProperties.malloc(extensions, probe);
                    return null;
                }
            }));
            assertSame(caller, MemoryStack.stackGet());
            assertEquals(remaining, caller.getPointer());
            assertEquals(42, data.get(0));
        }
    }

    @Test
    void failedProbeRestoresTheCallersStack() {
        var caller = MemoryStack.stackGet();
        assertThrows(
                IllegalStateException.class,
                () -> VulkanSupport.withProbeStack(() -> {
                    throw new IllegalStateException("no device");
                }));
        assertSame(caller, MemoryStack.stackGet());
    }
}
