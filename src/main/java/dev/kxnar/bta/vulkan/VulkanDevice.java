package dev.kxnar.bta.vulkan;

import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.VK13.*;

import java.util.ArrayDeque;
import java.util.Deque;
import net.minecraft.client.render.OpenGLHelper;
import org.lwjgl.glfw.GLFWVulkan;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceDepthClipControlFeaturesEXT;
import org.lwjgl.vulkan.VkPhysicalDeviceDriverProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceDynamicRenderingFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;
import org.lwjgl.vulkan.VkPhysicalDeviceSubgroupProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkQueueFamilyProperties;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;

/**
 * The connection to the GPU, and what is known about it. {@link VulkanSupport} has made sure before that there is one
 * with everything that the renderer cannot do without.
 */
final class VulkanDevice {
    static final VulkanDevice gpu = new VulkanDevice();

    /** The option vkProfile, see {@link FrameTimes}. */
    static final boolean PROFILE = Boolean.getBoolean("btaopt.vkProfile");

    private static final int VENDOR_AMD = 0x1002;

    /** @param result VkResult */
    static void check(int result) {
        if (result != VK_SUCCESS) throw new IllegalStateException("VkResult " + result);
    }

    static void need(boolean condition, String problem) {
        if (!condition) throw new IllegalStateException(problem);
    }

    // ---- Handles.

    private VkInstance instance;
    VkPhysicalDevice physical;
    VkDevice device;
    /** Everything goes through one queue, for drawing, copying and showing. */
    VkQueue queue;

    int queueFamily;
    /** VkSurfaceKHR of the game's window. */
    long surface;
    /** VkPipelineCache */
    long pipelineCache;

    GpuMemory memory;

    // ---- Properties.

    String name;
    /** Whether it has memory of its own, and does not share the computer's. */
    boolean isDiscrete;

    boolean isAmd;
    /** Whether this is Mesa's driver for AMD. */
    boolean isRadv;

    boolean canVoteInFragments;

    /** What the offset of uniforms has to be a multiple of. */
    int uniformAlignment;
    /** Longest side of an image. */
    int maxImageSize;
    /** Unsigned. */
    int maxStorageBufferBytes;

    /** The unit of the GPU's clock. */
    float nanosPerTick;
    /** Has as many of the lowest bits set as the GPU's clock has bits. 0 if there is no clock. */
    long clockMask;

    // ---- Features that some do not have.

    /** Whether pipelines can use a logic operation. */
    boolean hasLogicOperations;
    /** Whether pipelines can skip pixels by the depth that is there already. */
    boolean hasDepthBounds;
    /** Whether fragment shaders can write to buffers. */
    boolean fragmentsCanStore;
    /** Whether draws can read the image that they draw to. */
    boolean canReadTarget;
    /** Whether the GPU can find out by itself how many draws a list has. */
    boolean canCountDraws;

    // ---- Opening it.

    private final Deque<Runnable> cleanup = new ArrayDeque<>();

    /** Tasks run in the opposite order. */
    void whenClosed(Runnable task) {
        cleanup.push(task);
    }

    void open(long window) {
        instance = VulkanSupport.instance;
        need(instance != null, "Vulkan was not opened at startup");
        whenClosed(() -> vkDestroyInstance(instance, null));
        try (var stack = MemoryStack.stackPush()) {
            var out = stack.mallocLong(1);
            // GLFW knows whether this is an X11, Wayland or Windows window.
            check(GLFWVulkan.glfwCreateWindowSurface(instance, window, null, out));
            surface = out.get(0);
            whenClosed(() -> vkDestroySurfaceKHR(instance, surface, null));

            chooseDevice(stack);
            readProperties(stack);
            createDevice(stack);

            check(vkCreatePipelineCache(
                    device, VkPipelineCacheCreateInfo.calloc(stack).sType$Default(), null, out));
            pipelineCache = out.get(0);
            whenClosed(() -> vkDestroyPipelineCache(device, pipelineCache, null));
            memory = new GpuMemory(stack);
        }
        System.out.println("[BTA Optimisations] Vulkan renderer on " + name);
    }

    /** Takes the first device that can draw to the window. */
    private void chooseDevice(MemoryStack stack) {
        for (var candidate : VulkanSupport.devices()) {
            if (VulkanSupport.problemWith(candidate) != null) continue;
            var count = stack.ints(0);
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, count, null);
            var families = VkQueueFamilyProperties.calloc(count.get(0), stack);
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, count, families);
            for (int i = 0; i < families.capacity(); i++) {
                var canShow = stack.ints(0);
                check(vkGetPhysicalDeviceSurfaceSupportKHR(candidate, i, surface, canShow));
                boolean canDraw = (families.get(i).queueFlags() & VK_QUEUE_GRAPHICS_BIT) != 0;
                if (canShow.get(0) == 0 || !canDraw) continue;
                physical = candidate;
                queueFamily = i;
                int clockBits = families.get(i).timestampValidBits();
                // -1 has all 64 bits set. For a clock of 36 bits, this shifts in 28 zeros from the left.
                clockMask = clockBits == 0 ? 0 : -1L >>> 64 - clockBits;
                return;
            }
        }
        throw new IllegalStateException("No Vulkan device can draw to this window");
    }

    private void readProperties(MemoryStack stack) {
        var subgroup = VkPhysicalDeviceSubgroupProperties.calloc(stack).sType$Default();
        var driver =
                VkPhysicalDeviceDriverProperties.calloc(stack).sType$Default().pNext(subgroup.address());
        var all = VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(driver.address());
        vkGetPhysicalDeviceProperties2(physical, all);
        int required = VK_SUBGROUP_FEATURE_BASIC_BIT | VK_SUBGROUP_FEATURE_VOTE_BIT;
        canVoteInFragments = (subgroup.supportedStages() & VK_SHADER_STAGE_FRAGMENT_BIT) != 0
                && (subgroup.supportedOperations() & required) == required;
        VkPhysicalDeviceProperties basic = all.properties();
        name = basic.deviceNameString();
        isDiscrete = basic.deviceType() == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU;
        isAmd = basic.vendorID() == VENDOR_AMD;
        isRadv = driver.driverID() == VK_DRIVER_ID_MESA_RADV;
        var limits = basic.limits();
        uniformAlignment = Math.max(16, (int) limits.minUniformBufferOffsetAlignment());
        maxImageSize = limits.maxImageDimension2D();
        maxStorageBufferBytes = limits.maxStorageBufferRange();
        nanosPerTick = limits.timestampPeriod();
        // The debug screen and crash reports show these.
        OpenGLHelper.vendor = driver.driverNameString();
        OpenGLHelper.renderer = name;
        OpenGLHelper.version = driver.driverInfoString();
    }

    private void createDevice(MemoryStack stack) {
        var available = VkPhysicalDeviceFeatures.calloc(stack);
        vkGetPhysicalDeviceFeatures(physical, available);
        hasDepthBounds = available.depthBounds();
        hasLogicOperations = available.logicOp();
        fragmentsCanStore = available.fragmentStoresAndAtomics();
        // Only what the renderer uses, because some features cost speed when they are on.
        var enabled = VkPhysicalDeviceFeatures.calloc(stack)
                .geometryShader(true)
                .multiDrawIndirect(true)
                .drawIndirectFirstInstance(true)
                .depthBounds(hasDepthBounds)
                .logicOp(hasLogicOperations)
                .fragmentStoresAndAtomics(fragmentsCanStore);
        var availableNew = VkPhysicalDeviceVulkan12Features.calloc(stack).sType$Default();
        vkGetPhysicalDeviceFeatures2(
                physical,
                VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(availableNew.address()));
        canCountDraws = availableNew.drawIndirectCount();
        var enabledNew =
                VkPhysicalDeviceVulkan12Features.calloc(stack).sType$Default().drawIndirectCount(canCountDraws);
        var clipControl = VkPhysicalDeviceDepthClipControlFeaturesEXT.calloc(stack)
                .sType$Default()
                .depthClipControl(true)
                .pNext(enabledNew.address());
        var rendering = VkPhysicalDeviceDynamicRenderingFeatures.calloc(stack)
                .sType$Default()
                .dynamicRendering(true)
                .pNext(clipControl.address());

        var extensions = stack.mallocPointer(VulkanSupport.DEVICE_EXTENSIONS.size() + 1);
        for (String extension : VulkanSupport.DEVICE_EXTENSIONS) extensions.put(stack.UTF8(extension));
        long readFeature = findReadFeature(stack);
        canReadTarget = readFeature != 0;
        if (canReadTarget) {
            extensions.put(stack.UTF8(GammaCurve.EXTENSION));
            enabledNew.pNext(readFeature);
        }

        var queues = VkDeviceQueueCreateInfo.calloc(1, stack);
        queues.get(0).sType$Default().queueFamilyIndex(queueFamily).pQueuePriorities(stack.floats(1));
        var info = VkDeviceCreateInfo.calloc(stack)
                .sType$Default()
                .pNext(rendering.address())
                .pEnabledFeatures(enabled)
                .pQueueCreateInfos(queues)
                .ppEnabledExtensionNames(extensions.flip());
        var out = stack.mallocPointer(1);
        check(vkCreateDevice(physical, info, null, out));
        device = new VkDevice(out.get(0), physical, info);
        whenClosed(() -> vkDestroyDevice(device, null));
        vkGetDeviceQueue(device, queueFamily, 0, out);
        queue = new VkQueue(out.get(0), device);
    }

    /**
     * Whether the device has the feature that {@link GammaCurve} needs.
     *
     * @return the address of a VkPhysicalDeviceDynamicRenderingLocalReadFeaturesKHR that enables it, or 0. LWJGL's
     *     bindings are older than that structure. It has its type at byte 0, a pointer at 8 and the feature at 16.
     */
    private long findReadFeature(MemoryStack stack) {
        if (!VulkanSupport.extensionsOf(physical).contains(GammaCurve.EXTENSION)) return 0;
        var feature = stack.calloc(8, 24).putInt(0, GammaCurve.FEATURE_TYPE);
        long address = MemoryUtil.memAddress(feature);
        vkGetPhysicalDeviceFeatures2(
                physical,
                VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(address));
        return feature.getInt(16) != 0 ? address : 0;
    }

    void close() {
        while (!cleanup.isEmpty()) cleanup.pop().run();
    }

    /** Makes a VkSemaphore. */
    long createSemaphore(MemoryStack stack) {
        var out = stack.mallocLong(1);
        check(vkCreateSemaphore(device, VkSemaphoreCreateInfo.calloc(stack).sType$Default(), null, out));
        return out.get(0);
    }
}
