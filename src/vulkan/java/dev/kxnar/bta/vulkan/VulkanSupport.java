package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.check;
import static org.lwjgl.vulkan.KHRSwapchain.*;
import static org.lwjgl.vulkan.VK13.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import net.fabricmc.loader.api.FabricLoader;
import org.lwjgl.PointerBuffer;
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
 * Finds out before the game opens its window whether this computer can run the
 * Vulkan renderer. Runs on a startup thread. The instance stays open for {@link VulkanDevice}.
 */
public final class VulkanSupport {
    private VulkanSupport() {}

    private static final List<String> SURFACES = List.of(
            "VK_KHR_surface",
            "VK_KHR_xlib_surface",
            "VK_KHR_xcb_surface",
            "VK_KHR_wayland_surface",
            "VK_KHR_win32_surface");
    static final List<String> NEEDED =
            List.of(VK_KHR_SWAPCHAIN_EXTENSION_NAME, "VK_KHR_push_descriptor", "VK_EXT_depth_clip_control");
    /** Starts in a row that never showed a picture before the automatic choice gives up. */
    private static final int ATTEMPTS = 2;

    static VkInstance instance;
    private static boolean shown;

    /** Why Vulkan cannot be used, or null. */
    public static String problem(boolean automatic) {
        try {
            int failed = automatic ? failures() : 0;
            if (failed >= ATTEMPTS)
                return "Vulkan did not get as far as a picture " + failed + " times. Delete " + marker()
                        + " to try again";
            // Loads the native shader compiler.
            long compiler = Shaderc.shaderc_compiler_initialize();
            if (compiler == 0) return "shaderc initialization failed";
            Shaderc.shaderc_compiler_release(compiler);
            open();
            var list = devices();
            if (list.isEmpty()) return "there is no Vulkan device";
            String reason = null;
            for (var device : list) {
                String problem = lacks(device);
                if (problem == null) return null;
                if (reason == null) reason = problem;
            }
            return reason;
        } catch (Throwable thrown) {
            return "Vulkan is not available (" + thrown + ")";
        }
    }

    private static void open() {
        try (var stack = MemoryStack.stackPush()) {
            var count = stack.ints(0);
            check(vkEnumerateInstanceExtensionProperties((ByteBuffer) null, count, null));
            var found = VkExtensionProperties.calloc(count.get(0));
            try {
                check(vkEnumerateInstanceExtensionProperties((ByteBuffer) null, count, found));
                var names = new ArrayList<String>();
                for (var entry : found)
                    if (SURFACES.contains(entry.extensionNameString())) names.add(entry.extensionNameString());
                PointerBuffer enabled = stack.mallocPointer(names.size());
                for (String name : names) enabled.put(stack.UTF8(name));
                var app = VkApplicationInfo.calloc(stack)
                        .sType$Default()
                        .apiVersion(VK_API_VERSION_1_3)
                        .pApplicationName(stack.UTF8("Better than Adventure!"));
                var info = VkInstanceCreateInfo.calloc(stack)
                        .sType$Default()
                        .pApplicationInfo(app)
                        .ppEnabledExtensionNames(enabled.flip());
                var out = stack.mallocPointer(1);
                check(vkCreateInstance(info, null, out));
                instance = new VkInstance(out.get(0), info);
            } finally {
                found.free();
            }
        }
    }

    /** Discrete ones first. */
    static List<VkPhysicalDevice> devices() {
        try (var stack = MemoryStack.stackPush()) {
            var count = stack.ints(0);
            check(vkEnumeratePhysicalDevices(instance, count, null));
            var handles = stack.mallocPointer(count.get(0));
            check(vkEnumeratePhysicalDevices(instance, count, handles));
            var result = new ArrayList<VkPhysicalDevice>();
            var props = VkPhysicalDeviceProperties.malloc(stack);
            int discrete = 0;
            for (int i = 0; i < handles.capacity(); i++) {
                var device = new VkPhysicalDevice(handles.get(i), instance);
                vkGetPhysicalDeviceProperties(device, props);
                if (props.deviceType() == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU) result.add(discrete++, device);
                else result.add(device);
            }
            return result;
        }
    }

    static boolean has(VkPhysicalDevice device, String extension) {
        try (var stack = MemoryStack.stackPush()) {
            var count = stack.ints(0);
            check(vkEnumerateDeviceExtensionProperties(device, (ByteBuffer) null, count, null));
            var list = VkExtensionProperties.malloc(count.get(0));
            try {
                check(vkEnumerateDeviceExtensionProperties(device, (ByteBuffer) null, count, list));
                for (var entry : list) if (entry.extensionNameString().equals(extension)) return true;
            } finally {
                list.free();
            }
            return false;
        }
    }

    /** What the renderer needs and this device does not have, or null. */
    static String lacks(VkPhysicalDevice device) {
        try (var stack = MemoryStack.stackPush()) {
            var props = VkPhysicalDeviceProperties.malloc(stack);
            vkGetPhysicalDeviceProperties(device, props);
            String who = props.deviceNameString() + " ";
            if (props.deviceType() == VK_PHYSICAL_DEVICE_TYPE_CPU) return who + "is a software renderer";
            if (props.apiVersion() < VK_API_VERSION_1_3) return who + "does not support Vulkan 1.3";
            var count = stack.ints(0);
            check(vkEnumerateDeviceExtensionProperties(device, (ByteBuffer) null, count, null));
            var needed = new TreeSet<>(NEEDED);
            var list = VkExtensionProperties.malloc(count.get(0));
            try {
                check(vkEnumerateDeviceExtensionProperties(device, (ByteBuffer) null, count, list));
                for (var entry : list) needed.remove(entry.extensionNameString());
            } finally {
                list.free();
            }
            if (!needed.isEmpty()) return who + "lacks " + needed.first();
            var push = VkPhysicalDevicePushDescriptorPropertiesKHR.calloc(stack).sType$Default();
            vkGetPhysicalDeviceProperties2(
                    device,
                    VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(push.address()));
            if (push.maxPushDescriptors() < 14) return who + "has too few push descriptors";
            var format = VkFormatProperties.malloc(stack);
            vkGetPhysicalDeviceFormatProperties(device, VK_FORMAT_D32_SFLOAT, format);
            int usage = VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT | VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT;
            if ((format.optimalTilingFeatures() & usage) != usage) return who + "cannot sample depth";
            var clip = VkPhysicalDeviceDepthClipControlFeaturesEXT.calloc(stack).sType$Default();
            var dyn = VkPhysicalDeviceDynamicRenderingFeatures.calloc(stack)
                    .sType$Default()
                    .pNext(clip.address());
            var f = VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(dyn.address());
            vkGetPhysicalDeviceFeatures2(device, f);
            var base = f.features();
            if (!base.geometryShader()
                    || !base.multiDrawIndirect()
                    || !base.drawIndirectFirstInstance()
                    || !dyn.dynamicRendering()
                    || !clip.depthClipControl()) return who + "lacks a feature";
            return null;
        }
    }

    // ---- A driver that kills the process must not do so at every start.

    private static Path marker() {
        return FabricLoader.getInstance().getConfigDir().resolve("btaoptimisations.vulkan-starting");
    }

    private static int failures() {
        try {
            return Files.exists(marker())
                    ? Integer.parseInt(Files.readString(marker()).trim())
                    : 0;
        } catch (IOException | NumberFormatException e) {
            return 0;
        }
    }

    static void starting() {
        try {
            Files.writeString(marker(), Integer.toString(failures() + 1));
        } catch (IOException e) {
            System.out.println("[BTA Optimisations] Cannot write " + marker() + ": " + e);
        }
    }

    static void shown() {
        if (shown) return;
        shown = true;
        try {
            Files.deleteIfExists(marker());
        } catch (IOException e) {
            System.out.println("[BTA Optimisations] Cannot delete " + marker() + ": " + e);
        }
    }
}
