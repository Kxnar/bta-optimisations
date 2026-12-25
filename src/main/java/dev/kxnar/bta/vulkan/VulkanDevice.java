package dev.kxnar.bta.vulkan;

import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
import static org.lwjgl.vulkan.VK13.*;

import dev.kxnar.bta.mesh.RendererChoice;
import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.threads.WorkerLimit;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import net.minecraft.client.render.OpenGLHelper;
import org.lwjgl.glfw.GLFWVulkan;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkExportMemoryAllocateInfo;
import org.lwjgl.vulkan.VkExternalMemoryBufferCreateInfo;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceDepthClipControlFeaturesEXT;
import org.lwjgl.vulkan.VkPhysicalDeviceDriverProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceDynamicRenderingFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;
import org.lwjgl.vulkan.VkPhysicalDeviceSubgroupProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkQueueFamilyProperties;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkSubmitInfo;

/** Single Vulkan queue, two independently fenced upload rings. Resources die
 * after the frame that last referenced them, even on a live atlas rebuild. */
final class VulkanDevice {
    static final int START = SmallStreamCache.BYTES;
    static final int M = 1 << 20;

    static void check(int r) {
        if (r != VK_SUCCESS) throw new IllegalStateException("VkResult " + r);
    }

    static void need(boolean b, String reason) {
        if (!b) throw new IllegalStateException(reason);
    }

    static final boolean PROFILE = Boolean.getBoolean("btaopt.vkProfile");
    static final VulkanDevice gpu = new VulkanDevice();
    VkInstance instance;
    VkPhysicalDevice physical;
    VkDevice dev;
    VkQueue queue;
    long surface, pipelineCache;
    FrameSubmitter flight;
    int family, alignment, maximum, maxArrayLayers, storageAlignment, storageLimit;
    float nsPerTick;
    long timeMask, measured, deviceNs, acquireNs, submitNs, presentNs, overflows, syncs;
    int highWater;

    String stats() {
        return " ring_flush=" + overflows + " syncs=" + syncs + " ring_peak=" + highWater
                + " cached_stages=" + ShaderCache.hits + " compiled_stages=" + ShaderCache.misses
                + " reuse_bytes="
                + Arrays.stream(frames).mapToLong(f -> f.streams.saved).sum()
                + " samples=" + measured + " gpu_ns=" + deviceNs + " acquire_ns=" + acquireNs
                + " submit_ns=" + submitNs + " present_ns=" + presentNs;
    }

    String name;
    int[] types;
    long[] heaps;
    final Deque<Runnable> cleanup = new ArrayDeque<>();
    final Slot[] frames = {new Slot(), new Slot(), new Slot(), new Slot()};

    static final class Slot {
        VkCommandBuffer cmd, visibility;
        boolean grouped;
        long timestamps;
        final FrameTimes times = PROFILE ? new FrameTimes() : null;
        Buffer arena;
        long fence, acquire;
        boolean busy;
        int used;
        final SmallStreamCache streams = new SmallStreamCache();
        final List<Runnable> retired = new ArrayList<>();
        /** Space in the terrain buffer that this frame was the last to use. */
        final LongArrayList freed = new LongArrayList();
    }

    Slot slot;
    int cursor;
    long sent, allocated, peak, upload, waitNs;
    VkCommandBuffer cmd;
    boolean rendering, waitAcquire, bounds, probes;
    /** Whether draws can read the image they draw to. */
    boolean local, amd, mesa, discrete, indirectCount, subgroupVote;

    VulkanTexture color, depth;
    long lastPipeline;

    /** Whether pipelines may use a logic operation. */
    boolean logic;

    void open(long window) {
        try (var stack = MemoryStack.stackPush()) {
            instance = VulkanSupport.instance;
            need(instance != null, "Vulkan was not opened at startup");
            cleanup.push(() -> vkDestroyInstance(instance, null));
            var p = stack.mallocPointer(1);
            var out = stack.mallocLong(1);
            // GLFW knows whether this is an X11, Wayland or Windows window.
            check(GLFWVulkan.glfwCreateWindowSurface(instance, window, null, out));
            surface = out.get(0);
            cleanup.push(() -> vkDestroySurfaceKHR(instance, surface, null));
            var count = stack.ints(0);
            for (var candidate : VulkanSupport.devices()) {
                if (VulkanSupport.lacks(candidate) != null) continue;
                vkGetPhysicalDeviceQueueFamilyProperties(candidate, count, null);
                var families = VkQueueFamilyProperties.calloc(count.get(0), stack);
                vkGetPhysicalDeviceQueueFamilyProperties(candidate, count, families);
                var ok = stack.ints(0);
                for (family = 0; family < families.capacity(); family++) {
                    check(vkGetPhysicalDeviceSurfaceSupportKHR(candidate, family, surface, ok));
                    if (ok.get(0) != 0 && (families.get(family).queueFlags() & VK_QUEUE_GRAPHICS_BIT) != 0) break;
                }
                if (family == families.capacity()) continue;
                physical = candidate;
                int bits = families.get(family).timestampValidBits();
                if (bits > 0) timeMask = -1L >>> (64 - bits);
                break;
            }
            need(physical != null, "No Vulkan device can draw to this window");
            var props = VkPhysicalDeviceProperties.malloc(stack);
            vkGetPhysicalDeviceProperties(physical, props);
            var f = VkPhysicalDeviceFeatures.calloc(stack);
            vkGetPhysicalDeviceFeatures(physical, f);
            name = props.deviceNameString();
            discrete = props.deviceType() == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU;
            amd = props.vendorID() == 0x1002;
            // For the debug screen and crash reports.
            var subgroup = VkPhysicalDeviceSubgroupProperties.calloc(stack).sType$Default();
            var driver = VkPhysicalDeviceDriverProperties.calloc(stack)
                    .sType$Default()
                    .pNext(subgroup.address());
            vkGetPhysicalDeviceProperties2(
                    physical,
                    VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(driver.address()));
            subgroupVote = (subgroup.supportedStages() & VK_SHADER_STAGE_FRAGMENT_BIT) != 0
                    && (subgroup.supportedOperations() & (VK_SUBGROUP_FEATURE_BASIC_BIT | VK_SUBGROUP_FEATURE_VOTE_BIT))
                            == (VK_SUBGROUP_FEATURE_BASIC_BIT | VK_SUBGROUP_FEATURE_VOTE_BIT);
            mesa = driver.driverID() == VK_DRIVER_ID_MESA_RADV && !Boolean.getBoolean("btaopt.disable.apart");
            OpenGLHelper.vendor = driver.driverNameString();
            OpenGLHelper.renderer = name;
            OpenGLHelper.version = driver.driverInfoString();
            alignment = Math.max(16, (int) props.limits().minUniformBufferOffsetAlignment());
            storageAlignment = Math.max(16, (int) props.limits().minStorageBufferOffsetAlignment());
            storageLimit = props.limits().maxStorageBufferRange();
            maximum = props.limits().maxImageDimension2D();
            maxArrayLayers = props.limits().maxImageArrayLayers();
            nsPerTick = props.limits().timestampPeriod();
            var queues = VkDeviceQueueCreateInfo.calloc(1, stack);
            queues.get(0).sType$Default().queueFamilyIndex(family).pQueuePriorities(stack.floats(1));
            var enabled = VkPhysicalDeviceFeatures.calloc(stack)
                    .geometryShader(true)
                    .multiDrawIndirect(true)
                    .drawIndirectFirstInstance(true)
                    .depthBounds(bounds = f.depthBounds())
                    .logicOp(logic = f.logicOp())
                    .fragmentStoresAndAtomics(probes = f.fragmentStoresAndAtomics());
            // Query support separately. Never enable all features reported by a driver.
            var v12Query = VkPhysicalDeviceVulkan12Features.calloc(stack).sType$Default();
            vkGetPhysicalDeviceFeatures2(
                    physical,
                    VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(v12Query.address()));
            indirectCount = v12Query.drawIndirectCount();
            var v12 = VkPhysicalDeviceVulkan12Features.calloc(stack)
                    .sType$Default()
                    .drawIndirectCount(indirectCount);
            var clip = VkPhysicalDeviceDepthClipControlFeaturesEXT.calloc(stack)
                    .sType$Default()
                    .depthClipControl(true)
                    .pNext(v12.address());
            var dyn = VkPhysicalDeviceDynamicRenderingFeatures.calloc(stack)
                    .sType$Default()
                    .dynamicRendering(true)
                    .pNext(clip.address());
            local = VulkanSupport.has(physical, GammaCurve.EXTENSION);
            var extensions = stack.mallocPointer(VulkanSupport.NEEDED.size() + 1);
            for (String name : VulkanSupport.NEEDED) extensions.put(stack.UTF8(name));
            if (local) {
                // VkPhysicalDeviceDynamicRenderingLocalReadFeaturesKHR is newer than these bindings.
                var read = stack.calloc(8, 24).putInt(0, GammaCurve.LAYOUT);
                vkGetPhysicalDeviceFeatures2(
                        physical,
                        VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(MemoryUtil.memAddress(read)));
                local = read.getInt(16) != 0;
                if (local) {
                    extensions.put(stack.UTF8(GammaCurve.EXTENSION));
                    v12.pNext(MemoryUtil.memAddress(read));
                }
            }
            var create = VkDeviceCreateInfo.calloc(stack)
                    .sType$Default()
                    .pNext(dyn.address())
                    .pEnabledFeatures(enabled)
                    .pQueueCreateInfos(queues)
                    .ppEnabledExtensionNames(extensions.flip());
            check(vkCreateDevice(physical, create, null, p));
            dev = new VkDevice(p.get(0), physical, create);
            cleanup.push(() -> vkDestroyDevice(dev, null));
            vkGetDeviceQueue(dev, family, 0, p);
            queue = new VkQueue(p.get(0), dev);
            check(vkCreatePipelineCache(
                    dev, VkPipelineCacheCreateInfo.calloc(stack).sType$Default(), null, out));
            pipelineCache = out.get(0);
            cleanup.push(() -> vkDestroyPipelineCache(dev, pipelineCache, null));
            var memory = VkPhysicalDeviceMemoryProperties.malloc(stack);
            vkGetPhysicalDeviceMemoryProperties(physical, memory);
            types = new int[memory.memoryTypeCount()];
            heaps = new long[types.length];
            for (int i = 0; i < types.length; i++) {
                types[i] = memory.memoryTypes(i).propertyFlags();
                heaps[i] = memory.memoryHeaps(memory.memoryTypes(i).heapIndex()).size();
            }
            // The queue owner can be submitting the other slot. Pool
            // synchronization is local to a slot, including visibility work.
            var cmds = stack.mallocPointer(2);
            for (Slot frame : frames) {
                check(vkCreateCommandPool(
                        dev,
                        VkCommandPoolCreateInfo.calloc(stack)
                                .sType$Default()
                                .queueFamilyIndex(family)
                                .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT),
                        null,
                        out));
                long pool = out.get(0);
                cleanup.push(() -> vkDestroyCommandPool(dev, pool, null));
                check(vkAllocateCommandBuffers(
                        dev,
                        VkCommandBufferAllocateInfo.calloc(stack)
                                .sType$Default()
                                .commandPool(pool)
                                .commandBufferCount(2),
                        cmds.clear()));
                frame.cmd = new VkCommandBuffer(cmds.get(), dev);
                frame.visibility = new VkCommandBuffer(cmds.get(), dev);
                if (PROFILE && timeMask != 0) {
                    check(vkCreateQueryPool(
                            dev,
                            VkQueryPoolCreateInfo.calloc(stack)
                                    .sType$Default()
                                    .queryType(VK_QUERY_TYPE_TIMESTAMP)
                                    .queryCount(FRAME_QUERIES + FrameTimes.QUERIES),
                            null,
                            out));
                    frame.timestamps = out.get(0);
                    cleanup.push(() -> vkDestroyQueryPool(dev, frame.timestamps, null));
                }
                check(vkCreateFence(dev, VkFenceCreateInfo.calloc(stack).sType$Default(), null, out));
                frame.fence = out.get(0);
                frame.acquire = semaphore(stack);
                frame.arena = buffer(32 * M, true);
                cleanup.push(() -> {
                    frame.arena.free();
                    vkDestroyFence(dev, frame.fence, null);
                    vkDestroySemaphore(dev, frame.acquire, null);
                });
            }
        }
        if (FrameSubmitter.ACTIVE) {
            flight = new FrameSubmitter(queue);
            cleanup.push(flight::close);
        }
        begin();
        System.out.println("VULKAN_ONLY api=none device=" + name + " queue=" + family + " frames=" + frames.length);
    }

    long semaphore(MemoryStack stack) {
        var out = stack.mallocLong(1);
        check(vkCreateSemaphore(dev, VkSemaphoreCreateInfo.calloc(stack).sType$Default(), null, out));
        return out.get(0);
    }

    private static final int HOST = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
            LOCAL = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;

    private int type(int allowed, int flags) {
        for (int i = 0; i < types.length; i++) if ((allowed & 1 << i) != 0 && (types[i] & flags) == flags) return i;
        return -1;
    }

    /** Terrain memory is also allocated by another thread. */
    synchronized void account(long size) {
        allocated += size;
        peak = Math.max(peak, allocated);
    }

    private long allocate(MemoryStack stack, long size, int type) {
        return allocate(stack, size, type, false);
    }

    private long allocate(MemoryStack stack, long size, int type, boolean apart) {
        need(type >= 0, "No compatible Vulkan heap");
        var addr = stack.mallocLong(1);
        var export = !apart
                ? null
                : VkExportMemoryAllocateInfo.calloc(stack)
                        .sType$Default()
                        .handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT);
        check(vkAllocateMemory(
                dev,
                VkMemoryAllocateInfo.calloc(stack)
                        .sType$Default()
                        .allocationSize(size)
                        .memoryTypeIndex(type)
                        .pNext(export == null ? 0 : export.address()),
                null,
                addr));
        account(size);
        return addr.get(0);
    }

    long allocate(MemoryStack stack, VkMemoryRequirements r) {
        return allocate(stack, r.size(), type(r.memoryTypeBits(), LOCAL));
    }

    static final class Buffer {
        long id, memory, size;
        int length;
        ByteBuffer mapped;

        void free() {
            if (mapped != null) vkUnmapMemory(gpu.dev, memory);
            vkDestroyBuffer(gpu.dev, id, null);
            vkFreeMemory(gpu.dev, memory, null);
            gpu.account(-size);
        }
    }

    Buffer buffer(int length, boolean host) {
        return buffer(length, host ? HOST : LOCAL);
    }

    /** Video memory that the CPU can write to if there is enough of it. */
    Buffer direct(int length) {
        int both = type(-1, HOST | LOCAL);
        // Without resizable BAR only 256 MB are mapped, and drivers need some of that.
        boolean mapped = both >= 0 && heaps[both] >= (1L << 30) && !Boolean.getBoolean("btaopt.stageTerrain");
        return buffer(length, mapped ? HOST | LOCAL : LOCAL);
    }

    // Small buffers shared with the CPU. Prefer device-local host-visible memory
    // when a large BAR/UMA heap is available (e.g. integrated AMD GPUs).
    Buffer drawBuffer(int length, String option) {
        return buffer(length, HOST, !discrete || Boolean.getBoolean(option));
    }

    private Buffer buffer(int length, int flags) {
        return buffer(length, flags, false);
    }

    private Buffer buffer(int length, int flags, boolean preferLocal) {
        var buffer = new Buffer();
        buffer.length = length;
        try (var stack = MemoryStack.stackPush()) {
            var out = stack.mallocLong(1);
            // Mesa puts memory that nobody else can see under one lock with all of the queue. The kernel holds it
            // while it clears what a new buffer gets, and submissions wait for that. This has a lock of its own.
            boolean apart = mesa && !discrete && length >= 32 * M;
            var shared = !apart
                    ? null
                    : VkExternalMemoryBufferCreateInfo.calloc(stack)
                            .sType$Default()
                            .handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT);
            check(vkCreateBuffer(
                    dev,
                    VkBufferCreateInfo.calloc(stack)
                            .sType$Default()
                            .size(length)
                            .pNext(shared == null ? 0 : shared.address())
                            .usage(VK_BUFFER_USAGE_TRANSFER_SRC_BIT
                                    | VK_BUFFER_USAGE_TRANSFER_DST_BIT
                                    | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT
                                    | VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT
                                    | VK_BUFFER_USAGE_INDEX_BUFFER_BIT
                                    | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT
                                    | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT),
                    null,
                    out));
            buffer.id = out.get(0);
            var r = VkMemoryRequirements.malloc(stack);
            vkGetBufferMemoryRequirements(dev, buffer.id, r);
            buffer.size = r.size();
            int selected = type(r.memoryTypeBits(), flags);
            if (preferLocal) {
                int mapped = type(r.memoryTypeBits(), HOST | LOCAL);
                if (mapped >= 0 && heaps[mapped] >= (1L << 30)) selected = mapped;
                System.out.println("VK_DRAW_BUFFER bytes=" + length + " local="
                        + (selected >= 0 && (types[selected] & LOCAL) != 0));
            }
            buffer.memory = allocate(stack, buffer.size, selected, apart);
            check(vkBindBufferMemory(dev, buffer.id, buffer.memory, 0));
            if ((flags & HOST) != 0) {
                var p = stack.mallocPointer(1);
                check(vkMapMemory(dev, buffer.memory, 0, length, 0, p));
                buffer.mapped = MemoryUtil.memByteBuffer(p.get(0), length);
            }
            return buffer;
        }
    }

    /** Which of the submissions in flight is being recorded. */
    int frame() {
        return (cursor - 1) % frames.length;
    }

    /** Starts a new submission now if this much would not fit in the current one. */
    void ensure(int bytes) {
        if (slot.used + bytes > slot.arena.mapped.capacity()) flushUploads();
    }

    int reserve(int bytes, int align) {
        if (RendererChoice.AUDIT && TickSlicer.onTickThread()) throw new AssertionError("drawing from a tick");
        int start = (slot.used + align - 1) & -align;
        if (start + bytes > slot.arena.mapped.capacity()) {
            flushUploads();
            start = (slot.used + align - 1) & -align;
        }
        if (bytes < 0 || bytes > slot.arena.mapped.capacity() - start)
            throw new IllegalArgumentException("upload exceeds ring " + bytes);
        slot.used = start + bytes;
        upload += bytes;
        return start;
    }

    // A transfer can advance to the next slot without stalling the queue.
    // The fence protects its entire range, including the retained prefix.
    void flushUploads() {
        overflows++;
        send(0);
        begin();
    }

    // Frustum-only compute reads immutable host inputs. It never references
    // the scene, textures or attachments being built by the graphics buffer.
    VkCommandBuffer visibility(MemoryStack stack) {
        if (!slot.grouped) {
            check(vkResetCommandBuffer(slot.visibility, 0));
            check(vkBeginCommandBuffer(
                    slot.visibility,
                    VkCommandBufferBeginInfo.calloc(stack)
                            .sType$Default()
                            .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)));
            slot.grouped = true;
        }
        return slot.visibility;
    }

    /** Queries for the beginning and the end of a submission. Those of {@link FrameTimes} follow. */
    static final int FRAME_QUERIES = 2;

    long nanos(long from, long to) {
        return Math.round((double) nsPerTick * (to - from & timeMask));
    }

    private void sample(Slot frame) {
        if (frame.timestamps == 0) return;
        try (var stack = MemoryStack.stackPush()) {
            var pair = stack.mallocLong(2);
            check(vkGetQueryPoolResults(dev, frame.timestamps, 0, 2, pair, 8, VK_QUERY_RESULT_64_BIT));
            deviceNs += nanos(pair.get(0), pair.get(1));
            frame.times.collect(stack, frame.timestamps);
            measured++;
        }
    }

    private long started, pace;

    /**
     * How many frames may be on their way, this one included. The more there
     * are, the longer the GPU stays busy while the game is in a tick, but the
     * later a picture appears. So only as many as are done within some nine
     * milliseconds.
     */
    private int queue() {
        long now = System.nanoTime(), took = Math.min(now - started, 50_000_000);
        started = now;
        pace += (took - pace) / 16;
        return OpenGlOnVulkan.sync || pace > 3_000_000 ? 2 : pace > 2_250_000 ? 3 : 4;
    }

    private void await(Slot frame) {
        if (!frame.busy || vkGetFenceStatus(dev, frame.fence) == VK_SUCCESS) return;
        long t = System.nanoTime();
        check(vkWaitForFences(dev, frame.fence, true, 10_000_000_000L));
        t = System.nanoTime() - t;
        waitNs += t;
        // With vsync this also waits for the screen.
        if (!discrete && !OpenGlOnVulkan.sync) WorkerLimit.waitedForGpu(t);
    }

    void begin() {
        slot = frames[cursor++ % frames.length];
        int ahead = queue();
        if (ahead < frames.length) await(frames[(cursor - 1 + frames.length - ahead) % frames.length]);
        if (slot.busy) {
            await(slot);
            sample(slot);
            check(vkResetFences(dev, slot.fence));
            slot.busy = false;
        }
        for (var free : slot.retired) free.run();
        slot.retired.clear();
        OpenGlOnVulkan.ground.reclaim(slot);
        slot.grouped = false;
        slot.used = START;
        cmd = slot.cmd;
        try (var stack = MemoryStack.stackPush()) {
            check(vkResetCommandBuffer(cmd, 0));
            check(vkBeginCommandBuffer(
                    cmd,
                    VkCommandBufferBeginInfo.calloc(stack)
                            .sType$Default()
                            .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)));
        }
        lastPipeline = 0;
        if (slot.timestamps != 0)
            try (var stack = MemoryStack.stackPush()) {
                var first = visibility(stack);
                vkCmdResetQueryPool(first, slot.timestamps, 0, FRAME_QUERIES + FrameTimes.QUERIES);
                vkCmdWriteTimestamp(first, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, slot.timestamps, 0);
            }
    }

    void endPass() {
        OpenGlOnVulkan.pipe.stream.drain();
        if (rendering) {
            vkCmdEndRendering(cmd);
            rendering = false;
        }
    }

    static void submit(
            MemoryStack stack,
            VkQueue queue,
            VkCommandBuffer cmd,
            VkCommandBuffer visibility,
            long acquire,
            long signal,
            long fence) {
        var info = VkSubmitInfo.calloc(stack)
                .sType$Default()
                .pCommandBuffers(visibility != null ? stack.pointers(visibility, cmd) : stack.pointers(cmd));
        if (acquire != 0) {
            int mask = VK_PIPELINE_STAGE_TRANSFER_BIT
                    | (Swapchain.DIRECT ? VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT : 0);
            info.pWaitSemaphores(stack.longs(acquire)).waitSemaphoreCount(1).pWaitDstStageMask(stack.ints(mask));
        }
        if (signal != 0) info.pSignalSemaphores(stack.longs(signal));
        check(vkQueueSubmit(queue, info, fence));
    }

    void send(long signal) {
        send(signal, 0, -1);
    }

    void send(long signal, long chain, int index) {
        if (flight != null && flight.pending()) OpenGlOnVulkan.swap.complete();
        OpenGlOnVulkan.pipe.finishBackground();
        endPass();
        copies();
        OpenGlOnVulkan.settle();
        if (slot.timestamps != 0) vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, slot.timestamps, 1);
        highWater = Math.max(highWater, slot.used);
        check(vkEndCommandBuffer(cmd));
        try (var stack = MemoryStack.stackPush()) {
            if (slot.grouped) check(vkEndCommandBuffer(slot.visibility));
            if (chain != 0) flight.offer(slot, waitAcquire, signal, chain, index);
            else {
                long start = PROFILE ? System.nanoTime() : 0;
                submit(
                        stack,
                        queue,
                        cmd,
                        slot.grouped ? slot.visibility : null,
                        waitAcquire ? slot.acquire : 0,
                        signal,
                        slot.fence);
                if (PROFILE) submitNs += System.nanoTime() - start;
            }
            waitAcquire = false;
        }
        slot.busy = true;
        sent++;
    }

    void sync() {
        syncs++;
        send(0);
        check(vkQueueWaitIdle(queue));
        begin();
    }

    void close() {
        if (dev != null) {
            if (cmd != null) send(0);
            vkDeviceWaitIdle(dev);
            for (var frame : frames) if (frame.busy) sample(frame);
            for (var frame : frames) for (var r : frame.retired) r.run();
        }
        while (!cleanup.isEmpty()) cleanup.pop().run();
    }

    // Describe the actual last and next uses. A transfer of a texture or
    // presentation image does not need to stall independent vertex fetch.
    private static int stage(int layout) {
        return switch (layout) {
            case VK_IMAGE_LAYOUT_UNDEFINED -> VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
            case VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL ->
                VK_PIPELINE_STAGE_TRANSFER_BIT;
            case VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, GammaCurve.LAYOUT ->
                VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
            case VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL ->
                VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
            case VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL ->
                VK_PIPELINE_STAGE_VERTEX_SHADER_BIT
                        | VK_PIPELINE_STAGE_GEOMETRY_SHADER_BIT
                        | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
            case VK_IMAGE_LAYOUT_PRESENT_SRC_KHR -> VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT;
            default -> throw new IllegalStateException("unknown image layout " + layout);
        };
    }

    private static int access(int layout) {
        return switch (layout) {
            case VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR -> 0;
            case VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL -> VK_ACCESS_TRANSFER_READ_BIT;
            case VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL -> VK_ACCESS_TRANSFER_WRITE_BIT;
            case VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, GammaCurve.LAYOUT ->
                VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
            case VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL ->
                VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
            case VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL -> VK_ACCESS_SHADER_READ_BIT;
            default -> throw new IllegalStateException("unknown image layout " + layout);
        };
    }

    /** Textures with copies that have yet to be recorded. */
    final List<VulkanTexture> filling = new ArrayList<>();

    void copies() {
        if (filling.isEmpty()) return;
        endPass();
        for (var texture : filling) texture.fill();
        filling.clear();
    }

    /** Flush all queued texture copies and transition them to shader-read in one barrier before a pass starts. */
    void finishUploads() {
        if (filling.isEmpty()) return;
        endPass();
        try (var stack = MemoryStack.stackPush()) {
            int n = filling.size(), count = 0;
            var barriers = VkImageMemoryBarrier.calloc(n, stack);
            for (int i = 0; i < n; i++) {
                var texture = filling.get(i);
                if (!texture.fill()) continue;
                var b = barriers.get(count++)
                        .sType$Default()
                        .image(texture.id)
                        .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                        .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                        .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
                b.subresourceRange().set(texture.aspect, 0, texture.levels, 0, 1);
                texture.layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
                texture.loose = false;
            }
            filling.clear();
            if (count > 0) {
                barriers.limit(count);
                vkCmdPipelineBarrier(
                        cmd,
                        VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK_PIPELINE_STAGE_VERTEX_SHADER_BIT
                                | VK_PIPELINE_STAGE_GEOMETRY_SHADER_BIT
                                | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                        0,
                        null,
                        null,
                        barriers);
            }
        }
    }

    void barrier(long image, int aspect, int mip, int count, int old, int layout) {
        barrier(image, aspect, mip, count, 1, old, layout);
    }

    void barrier(long image, int aspect, int mip, int count, int layers, int old, int layout) {
        endPass();
        copies();
        try (var stack = MemoryStack.stackPush()) {
            var buffer = VkImageMemoryBarrier.calloc(1, stack);
            var e = buffer.get(0)
                    .sType$Default()
                    .image(image)
                    .oldLayout(old)
                    .newLayout(layout)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .srcAccessMask(access(old))
                    .dstAccessMask(access(layout));
            e.subresourceRange().set(aspect, mip, count, 0, layers);
            // The presentable image is acquired at TRANSFER. Its first layout
            // transition must also be ordered after that semaphore wait.
            int src = old == VK_IMAGE_LAYOUT_UNDEFINED ? stage(layout) : stage(old);
            vkCmdPipelineBarrier(cmd, src, stage(layout), 0, null, null, buffer);
        }
    }

    void bufferBarrier() {
        endPass();
        copies();
        try (var stack = MemoryStack.stackPush()) {
            var buffer = VkMemoryBarrier.calloc(1, stack);
            buffer.get(0)
                    .sType$Default()
                    .srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT | VK_ACCESS_MEMORY_READ_BIT)
                    .dstAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT);
            vkCmdPipelineBarrier(
                    cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, buffer, null, null);
        }
    }
}
