package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.check;
import static org.lwjgl.vulkan.KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME;
import static org.lwjgl.vulkan.VK13.*;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.lwjgl.system.Configuration;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceDepthClipControlFeaturesEXT;
import org.lwjgl.vulkan.VkPhysicalDeviceDynamicRenderingFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;
import org.lwjgl.vulkan.VkPhysicalDevicePushDescriptorPropertiesKHR;

/**
 * Finds out before the game opens its window whether this computer can run the Vulkan renderer. Runs on a startup
 * thread.
 */
public final class VulkanSupport {
    private VulkanSupport() {}

    private static final int PROBE_STACK_KIB = 256;

    /** Extensions that a device must have. {@link VulkanDevice} turns them on. */
    static final List<String> DEVICE_EXTENSIONS =
            List.of(VK_KHR_SWAPCHAIN_EXTENSION_NAME, "VK_KHR_push_descriptor", "VK_EXT_depth_clip_control");
    /** Every system has the first and at least one of the others. */
    private static final List<String> WINDOW_EXTENSIONS = List.of(
            "VK_KHR_surface",
            "VK_KHR_xlib_surface",
            "VK_KHR_xcb_surface",
            "VK_KHR_wayland_surface",
            "VK_KHR_win32_surface");

    /** Stays open for {@link VulkanDevice}. */
    static VkInstance instance;

    /**
     * @param isAutomatic whether the player has not asked for Vulkan
     * @return why Vulkan cannot be used, or null
     */
    public static String problem(boolean isAutomatic) {
        return FailedStarts.probe(isAutomatic, VulkanSupport::checkSupport);
    }

    private static String checkSupport() {
        try {
            System.out.println("[BTA Optimisations] Checking Vulkan support");
            if (Configuration.STACK_SIZE.get() == null) Configuration.STACK_SIZE.set(PROBE_STACK_KIB);
            return withProbeStack(VulkanSupport::probeDevices);
        } catch (Throwable thrown) {
            return "Vulkan is not available (" + thrown + ")";
        }
    }

    /**
     * LWJGL 3.3.3 reads STACK_SIZE once, possibly before our plugin runs. VkInstance then puts every device extension
     * on that thread's stack (260 bytes each). Its constructor always uses stackGet() and has no stack parameter.
     */
    static String withProbeStack(Supplier<String> probe) throws ReflectiveOperationException {
        var previous = MemoryStack.stackGet();
        int bytes = PROBE_STACK_KIB * 1024;
        if (previous.getPointer() >= bytes) return probe.get();

        // Only replace this thread's stack for the duration of the probe. A caller may have live frames on it.
        var field = MemoryStack.class.getDeclaredField("TLS");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        var stacks = (ThreadLocal<MemoryStack>) field.get(null);
        stacks.set(MemoryStack.create(bytes));
        try {
            return probe.get();
        } finally {
            stacks.set(previous);
        }
    }

    private static String probeDevices() {
        // Loads the native shader compiler.
        long compiler = Shaderc.shaderc_compiler_initialize();
        if (compiler == 0) return "the shader compiler does not start";
        Shaderc.shaderc_compiler_release(compiler);
        openInstance();
        String firstProblem = null;
        for (var device : devices()) {
            String problem = problemWith(device);
            if (problem == null) return null;
            if (firstProblem == null) firstProblem = problem;
        }
        return firstProblem == null ? "there is no Vulkan device" : firstProblem;
    }

    private static void openInstance() {
        try (var stack = MemoryStack.stackPush()) {
            var available = readExtensions(
                    (count, list) -> check(vkEnumerateInstanceExtensionProperties((ByteBuffer) null, count, list)));
            var enabled = stack.mallocPointer(WINDOW_EXTENSIONS.size());
            for (String name : WINDOW_EXTENSIONS) if (available.contains(name)) enabled.put(stack.UTF8(name));
            var application = VkApplicationInfo.calloc(stack)
                    .sType$Default()
                    .apiVersion(VK_API_VERSION_1_3)
                    .pApplicationName(stack.UTF8("Better than Adventure!"));
            var info = VkInstanceCreateInfo.calloc(stack)
                    .sType$Default()
                    .pApplicationInfo(application)
                    .ppEnabledExtensionNames(enabled.flip());
            var out = stack.mallocPointer(1);
            check(vkCreateInstance(info, null, out));
            instance = new VkInstance(out.get(0), info);
        }
    }

    /** Graphics cards first, and then what is integrated into processors. */
    static List<VkPhysicalDevice> devices() {
        try (var stack = MemoryStack.stackPush()) {
            var count = stack.ints(0);
            check(vkEnumeratePhysicalDevices(instance, count, null));
            var handles = stack.mallocPointer(count.get(0));
            check(vkEnumeratePhysicalDevices(instance, count, handles));
            var cards = new ArrayList<VkPhysicalDevice>();
            var others = new ArrayList<VkPhysicalDevice>();
            var properties = VkPhysicalDeviceProperties.malloc(stack);
            for (int i = 0; i < handles.capacity(); i++) {
                var device = new VkPhysicalDevice(handles.get(i), instance);
                vkGetPhysicalDeviceProperties(device, properties);
                boolean isCard = properties.deviceType() == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU;
                (isCard ? cards : others).add(device);
            }
            cards.addAll(others);
            return cards;
        }
    }

    /** What the renderer needs and this device does not have, or null. */
    static String problemWith(VkPhysicalDevice device) {
        try (var stack = MemoryStack.stackPush()) {
            var properties = VkPhysicalDeviceProperties.malloc(stack);
            vkGetPhysicalDeviceProperties(device, properties);
            String name = properties.deviceNameString() + " ";
            if (properties.deviceType() == VK_PHYSICAL_DEVICE_TYPE_CPU) return name + "is a software renderer";
            if (properties.apiVersion() < VK_API_VERSION_1_3) return name + "does not support Vulkan 1.3";
            var extensions = extensionsOf(device);
            for (String needed : DEVICE_EXTENSIONS) if (!extensions.contains(needed)) return name + "lacks " + needed;

            var push = VkPhysicalDevicePushDescriptorPropertiesKHR.calloc(stack).sType$Default();
            vkGetPhysicalDeviceProperties2(
                    device,
                    VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(push.address()));
            if (push.maxPushDescriptors() < ShaderBindings.COUNT) return name + "has too few push descriptors";

            var format = VkFormatProperties.malloc(stack);
            vkGetPhysicalDeviceFormatProperties(device, VK_FORMAT_D32_SFLOAT, format);
            int usage = VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT | VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT;
            if ((format.optimalTilingFeatures() & usage) != usage) return name + "cannot sample depth";

            var clipControl =
                    VkPhysicalDeviceDepthClipControlFeaturesEXT.calloc(stack).sType$Default();
            var rendering = VkPhysicalDeviceDynamicRenderingFeatures.calloc(stack)
                    .sType$Default()
                    .pNext(clipControl.address());
            var features =
                    VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(rendering.address());
            vkGetPhysicalDeviceFeatures2(device, features);
            boolean hasAll = features.features().geometryShader()
                    && features.features().multiDrawIndirect()
                    && features.features().drawIndirectFirstInstance()
                    && rendering.dynamicRendering()
                    && clipControl.depthClipControl();
            return hasAll ? null : name + "lacks a feature";
        }
    }

    static Set<String> extensionsOf(VkPhysicalDevice device) {
        return readExtensions(
                (count, list) -> check(vkEnumerateDeviceExtensionProperties(device, (ByteBuffer) null, count, list)));
    }

    private interface Enumeration {
        /** @param list null to only get the count */
        void call(int[] count, VkExtensionProperties.Buffer list);
    }

    private static Set<String> readExtensions(Enumeration enumeration) {
        var count = new int[1];
        enumeration.call(count, null);
        // There can be hundreds of them, which do not fit on LWJGL's stack.
        try (var list = VkExtensionProperties.malloc(count[0])) {
            enumeration.call(count, list);
            var names = new HashSet<String>();
            for (var extension : list) names.add(extension.extensionNameString());
            return names;
        }
    }
}
