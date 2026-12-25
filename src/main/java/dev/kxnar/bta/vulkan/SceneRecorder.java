package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static org.lwjgl.vulkan.KHRPushDescriptor.*;
import static org.lwjgl.vulkan.VK13.*;

import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.util.Arrays;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkClearAttachment;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkClearRect;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkViewport;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

/**
 * Single-producer graphics stream. Capture resolved handles, offsets and raw
 * values. No callback, entity, buffer view or client object crosses to the
 * recording thread. Vertex data and uniforms already belong to a fenced slot.
 * State deltas are relative to earlier packets in the same command buffer.
 */
final class SceneRecorder {
    private static final int THRESHOLD = Math.max(1, Integer.getInteger("btaopt.recorderBatch", 24));
    private static final int PIPE = 1,
            VERTEX = 2,
            SET = 3,
            VIEW = 4,
            RECT = 5,
            BIAS = 6,
            DRAW = 7,
            INDEX = 8,
            GRADE = 9,
            MULTI = 10,
            HEIGHT = 11,
            FILL = 12,
            GROUND = 13,
            STAMP = 14,
            CLEAR = 15,
            CURVE = 16,
            UNDER = 17;

    private static final class Page {
        long[] code = new long[8192];
        VkCommandBuffer cmd;
        long arena, layout;
        int cursor, draws, last = -1;

        void reset() {
            cursor = draws = 0;
            last = -1;
            cmd = null;
        }

        void put(long v) {
            code[cursor++] = v;
        }

        void op(int op) {
            last = -1;
            put(op);
        }
    }

    private Page page = new Page(), spare = new Page();
    // Draws set aside to be recorded behind later ones.
    private final Page late = new Page();
    private Page home;
    private final Object gate = new Object();
    private volatile Page flight;
    private Throwable failure;
    private Thread recorder;
    private boolean stop;
    private long offloaded, recorded, grouped, batches;
    private int next, limit;
    private long serial = -1;
    private final Encoder encoder = new Encoder();

    void init() {
        if (!Boolean.getBoolean("btaopt.disable.recorder")) {
            recorder = new Thread(null, this::run, "BTA Vulkan recorder", 0, false);
            recorder.setDaemon(true);
            recorder.start();
        }
        gpu.cleanup.push(this::close);
    }

    private void run() {
        while (true) {
            Page p;
            synchronized (gate) {
                while (flight == null && !stop) {
                    try {
                        gate.wait();
                    } catch (InterruptedException ignored) {
                        /* close always signals stop */
                    }
                }
                if (stop) return;
                p = flight;
            }
            try {
                encoder.encode(p);
            } catch (Throwable thrown) {
                failure = thrown;
            } finally {
                p.reset();
                synchronized (gate) {
                    spare = p;
                    flight = null;
                    gate.notifyAll();
                }
            }
        }
    }

    private void acquire() {
        if (flight != null) {
            boolean interrupted = false;
            synchronized (gate) {
                while (flight != null)
                    try {
                        gate.wait();
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
        if (failure != null) throw new IllegalStateException("Vulkan command recording failed", failure);
    }

    private static void seal(Page page) {
        page.cmd = gpu.cmd;
        page.arena = gpu.slot.arena.id;
        page.layout = OpenGlOnVulkan.pipe.layout;
    }
    // Pass changes, transfers, readbacks, queries and queue submission all join
    // here. For a short tail the producer can reclaim recording ownership.
    void drain() {
        acquire();
        Page p = home != null ? home : page;
        if (p.cursor == 0) return;
        seal(p);
        encoder.encode(p);
        p.reset();
    }

    void setAside(boolean on) {
        if (on == (home != null)) return;
        page.last = -1;
        if (on) {
            home = page;
            page = late;
        } else {
            page = home;
            home = null;
        }
    }
    /** Records everything that was set aside. */
    void splice() {
        if (late.cursor == 0) return;
        if (page.cursor + late.cursor > page.code.length - 192) {
            drain();
            seal(late);
            encoder.encode(late);
        } else {
            System.arraycopy(late.code, 0, page.code, page.cursor, late.cursor);
            page.cursor += late.cursor;
            page.last = -1;
            page.draws += late.draws;
        }
        late.reset();
    }

    private void close() {
        if (recorder != null) {
            synchronized (gate) {
                stop = true;
                gate.notifyAll();
            }
            boolean interrupted = false;
            while (recorder.isAlive())
                try {
                    recorder.join();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            if (interrupted) Thread.currentThread().interrupt();
        }
        encoder.free();
    }

    String stats() {
        return "SCENE_PACKETS draws=" + recorded + " merged=" + grouped + " worker_draws=" + offloaded + " pages="
                + batches;
    }

    private void finishDraw() {
        recorded++;
        int size = ++page.draws;
        if (home != null) {
            if (page.cursor >= page.code.length - 192) page.code = Arrays.copyOf(page.code, page.code.length * 2);
            return;
        }
        if (size < THRESHOLD && page.cursor < page.code.length - 192) return;
        if (recorder == null) {
            if (page.cursor >= page.code.length - 192) drain();
            return;
        }
        if (flight != null && page.cursor < page.code.length - 192) return;
        hand();
    }

    private void hand() {
        acquire();
        offloaded += page.draws;
        batches++;
        seal(page);
        synchronized (gate) {
            Page sent = page;
            page = spare;
            spare = null;
            flight = sent;
            gate.notifyAll();
        }
    }

    void pipeline(long handle) {
        page.op(PIPE);
        page.put(handle);
    }

    void index(long handle) {
        page.op(INDEX);
        page.put(handle);
    }

    void vertices(int first, int end, long[] buffers, int[] offsets) {
        page.op(VERTEX);
        page.put(first);
        page.put(end - first);
        for (int i = first; i < end; i++) {
            page.put(buffers[i]);
            page.put(offsets[i]);
        }
    }

    void descriptors(int mask, int[] offsets, int[] sizes, long[] views, long[] samplers, long storage) {
        page.op(SET);
        page.put(mask);
        for (int m = mask; m != 0; m &= m - 1) {
            int i = Integer.numberOfTrailingZeros(m);
            if (i < 4) {
                page.put(offsets[i]);
                page.put(sizes[i]);
            } else if (i == 12) page.put(storage);
            else {
                page.put(views[i - 4]);
                page.put(samplers[i - 4]);
            }
        }
    }

    void viewport(int[] v, int height, boolean origin) {
        page.op(origin ? HEIGHT : VIEW);
        page.put(height);
        for (int i = 0; i < 4; i++) page.put(v[i]);
    }

    void grade(float[] rows) {
        page.op(GRADE);
        for (int i = 0; i < 12; i += 2)
            page.put(Integer.toUnsignedLong(Float.floatToRawIntBits(rows[i]))
                    | (long) Float.floatToRawIntBits(rows[i + 1]) << 32);
    }

    void curve(float power) {
        page.op(CURVE);
        page.put(Float.floatToRawIntBits(power));
    }
    /**
     * The next draw reads what earlier ones have written.
     * @param view the image, or 0 if that is bound already
     */
    void under(long view) {
        page.op(UNDER);
        page.put(view);
    }
    /** One colour wherever the pipeline lets it through. */
    void fill(long pipeline, float[] rgba) {
        page.op(FILL);
        page.put(pipeline);
        for (int i = 0; i < 4; i++) page.put(Float.floatToRawIntBits(rgba[i]));
        finishDraw();
    }

    void scissor(int x, int y, int w, int h) {
        page.op(RECT);
        page.put(x);
        page.put(y);
        page.put(w);
        page.put(h);
    }

    void bias(float units, float slope) {
        page.op(BIAS);
        page.put(Float.floatToRawIntBits(units));
        page.put(Float.floatToRawIntBits(slope));
    }

    void terrain(int at, int n) {
        page.op(MULTI);
        page.put(at);
        page.put(n);
        finishDraw();
    }

    /** Terrain that is still to be found. The recording thread starts on it at once. */
    void ground(int kind) {
        page.op(GROUND);
        page.put(kind);
        recorded++;
        page.draws++;
        if (kind == 0 && recorder != null && home == null) hand();
    }
    /** Clears part of the attachments within the pass. */
    void clear(int aspects, VkClearColorValue colour, float depth, VkRect2D area) {
        page.op(CLEAR);
        page.put(aspects);
        for (int i = 0; i < 4; i++) page.put(Float.floatToRawIntBits(colour.float32(i)));
        page.put(Float.floatToRawIntBits(depth));
        page.put(area.offset().x());
        page.put(area.offset().y());
        page.put(area.extent().width());
        page.put(area.extent().height());
        finishDraw();
    }

    void stamp(long pool, int index) {
        page.op(STAMP);
        page.put(pool);
        page.put(index);
    }

    // Contiguous commands share one indirect call only when no graphics
    // state changed. A draw-ID observing shader always gets a fresh run.
    void draw(int count, int instances, int start, boolean independent) {
        if (serial != gpu.sent || next >= limit) {
            serial = gpu.sent;
            int bytes = Math.min(1024, (gpu.slot.arena.mapped.capacity() - gpu.slot.used - 15) & -16);
            need(bytes >= 16, "no space for scene commands");
            next = gpu.reserve(bytes, 16);
            limit = next + bytes;
            gpu.upload -= bytes;
        }
        int pos = next;
        next += 16;
        gpu.upload += 16;
        gpu.slot
                .arena
                .mapped
                .putInt(pos, count)
                .putInt(pos + 4, instances)
                .putInt(pos + 8, start)
                .putInt(pos + 12, 0);
        int last = page.last;
        if (independent && last >= 0 && page.code[last] + 16 * page.code[last + 1] == pos) {
            page.code[last + 1]++;
            grouped++;
        } else {
            page.op(DRAW);
            if (independent) page.last = page.cursor;
            page.put(pos);
            page.put(1);
        }
        finishDraw();
    }

    private static final class Encoder {
        private final LongBuffer ids = MemoryUtil.memAllocLong(8), offsets = MemoryUtil.memAllocLong(8);
        private final VkViewport.Buffer viewport = VkViewport.calloc(1);
        private final VkRect2D.Buffer clip = VkRect2D.calloc(1);
        private final VkWriteDescriptorSet.Buffer sets = VkWriteDescriptorSet.calloc(13);
        private final VkDescriptorBufferInfo.Buffer[] buffers = new VkDescriptorBufferInfo.Buffer[5];
        private final VkDescriptorImageInfo.Buffer[] images = new VkDescriptorImageInfo.Buffer[8];
        private final FloatBuffer origin = MemoryUtil.memAllocFloat(1), rows = MemoryUtil.memAllocFloat(12);
        private final VkClearAttachment.Buffer cleared = VkClearAttachment.calloc(2);
        private final VkClearRect.Buffer area = VkClearRect.calloc(1);
        private final VkMemoryBarrier.Buffer written = VkMemoryBarrier.calloc(1);

        Encoder() {
            written.get(0)
                    .sType$Default()
                    .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_INPUT_ATTACHMENT_READ_BIT);
            for (int i = 0; i < 5; i++) buffers[i] = VkDescriptorBufferInfo.calloc(1);
            for (int i = 0; i < 8; i++) images[i] = VkDescriptorImageInfo.calloc(1);
        }

        void free() {
            MemoryUtil.memFree(ids);
            MemoryUtil.memFree(offsets);
            MemoryUtil.memFree(origin);
            MemoryUtil.memFree(rows);
            viewport.free();
            clip.free();
            sets.free();
            cleared.free();
            area.free();
            written.free();
            for (var buffer : buffers) buffer.free();
            for (var i : images) i.free();
        }

        void encode(Page page) {
            var cmd = page.cmd;
            long[] a = page.code;
            int i = 0;
            while (i < page.cursor) {
                int op = (int) a[i++];
                switch (op) {
                    case PIPE -> vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, a[i++]);
                    case INDEX -> vkCmdBindIndexBuffer(cmd, a[i++], 0, VK_INDEX_TYPE_UINT16);
                    case VERTEX -> {
                        int first = (int) a[i++], n = (int) a[i++];
                        ids.limit(n);
                        offsets.limit(n);
                        for (int j = 0; j < n; j++) {
                            ids.put(j, a[i++]);
                            offsets.put(j, a[i++]);
                        }
                        vkCmdBindVertexBuffers(cmd, first, ids, offsets);
                    }
                    case SET -> {
                        sets.clear();
                        int n = 0;
                        for (int mask = (int) a[i++]; mask != 0; mask &= mask - 1) {
                            int k = Integer.numberOfTrailingZeros(mask);
                            var w = sets.get(n++);
                            w.clear();
                            w.sType$Default().dstBinding(k).descriptorCount(1);
                            if (k == 12) {
                                buffers[4].get(0).set(a[i++], 0, VK_WHOLE_SIZE);
                                w.descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                                        .pBufferInfo(buffers[4]);
                            } else if (k < 4) {
                                buffers[k].get(0).set(page.arena, a[i++], a[i++]);
                                w.descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                                        .pBufferInfo(buffers[k]);
                            } else {
                                var image = images[k - 4];
                                long view = a[i++];
                                image.get(0).set(a[i++], view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                                w.descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                                        .pImageInfo(image);
                            }
                        }
                        vkCmdPushDescriptorSetKHR(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, page.layout, 0, sets.limit(n));
                    }
                    case VIEW, HEIGHT -> {
                        int h = (int) a[i++], x = (int) a[i++], y = (int) a[i++], w = (int) a[i++], d = (int) a[i++];
                        viewport.get(0).set(x, h > 0 ? h - y : y, w, h > 0 ? -d : d, 0, 1);
                        vkCmdSetViewport(cmd, 0, viewport);
                        if (op == HEIGHT)
                            vkCmdPushConstants(cmd, page.layout, VK_SHADER_STAGE_FRAGMENT_BIT, 0, origin.put(0, h));
                    }
                    case GRADE -> {
                        for (int k = 0; k < 12; k += 2) {
                            long pair = a[i++];
                            rows.put(k, Float.intBitsToFloat((int) pair))
                                    .put(k + 1, Float.intBitsToFloat((int) (pair >>> 32)));
                        }
                        vkCmdPushConstants(cmd, page.layout, VK_SHADER_STAGE_FRAGMENT_BIT, 16, rows);
                    }
                    case CURVE -> {
                        float power = Float.intBitsToFloat((int) a[i++]);
                        rows.put(0, power).put(1, 1 / power).limit(2);
                        vkCmdPushConstants(cmd, page.layout, VK_SHADER_STAGE_FRAGMENT_BIT, 8, rows);
                        rows.clear();
                    }
                    case UNDER -> {
                        long view = a[i++];
                        if (view != 0) {
                            var image = images[0];
                            image.get(0).set(0, view, GammaCurve.LAYOUT);
                            sets.clear();
                            var w = sets.get(0);
                            w.clear();
                            w.sType$Default()
                                    .dstBinding(14)
                                    .descriptorCount(1)
                                    .descriptorType(VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT)
                                    .pImageInfo(image);
                            vkCmdPushDescriptorSetKHR(
                                    cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, page.layout, 0, sets.limit(1));
                        }
                        vkCmdPipelineBarrier(
                                cmd,
                                VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                                VK_DEPENDENCY_BY_REGION_BIT,
                                written,
                                null,
                                null);
                    }
                    case FILL -> {
                        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, a[i++]);
                        for (int k = 0; k < 4; k++) rows.put(k, Float.intBitsToFloat((int) a[i++]));
                        rows.limit(4);
                        vkCmdPushConstants(cmd, page.layout, VK_SHADER_STAGE_FRAGMENT_BIT, 64, rows);
                        rows.clear();
                        vkCmdDraw(cmd, 3, 1, 0, 0);
                    }
                    case RECT -> {
                        clip.get(0).offset().set((int) a[i++], (int) a[i++]);
                        clip.get(0).extent().set((int) a[i++], (int) a[i++]);
                        vkCmdSetScissor(cmd, 0, clip);
                    }
                    case BIAS ->
                        vkCmdSetDepthBias(
                                cmd, Float.intBitsToFloat((int) a[i++]), 0, Float.intBitsToFloat((int) a[i++]));
                    case DRAW, MULTI -> {
                        int pos = (int) a[i++], n = (int) a[i++];
                        if (op == DRAW) vkCmdDrawIndirect(cmd, page.arena, pos, n, 16);
                        else vkCmdDrawIndexedIndirect(cmd, page.arena, pos, n, 20);
                    }
                    case CLEAR -> {
                        int aspects = (int) a[i++], n = 0;
                        var values = cleared.get(0)
                                .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                                .clearValue()
                                .color();
                        for (int k = 0; k < 4; k++) values.float32(k, Float.intBitsToFloat((int) a[i++]));
                        if ((aspects & VK_IMAGE_ASPECT_COLOR_BIT) != 0) n++;
                        float depth = Float.intBitsToFloat((int) a[i++]);
                        if ((aspects & VK_IMAGE_ASPECT_DEPTH_BIT) != 0)
                            cleared.get(n++)
                                    .aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT)
                                    .clearValue()
                                    .depthStencil()
                                    .depth(depth);
                        var rect = area.get(0).layerCount(1).rect();
                        rect.offset().set((int) a[i++], (int) a[i++]);
                        rect.extent().set((int) a[i++], (int) a[i++]);
                        cleared.limit(n);
                        vkCmdClearAttachments(cmd, cleared, area);
                        cleared.clear();
                    }
                    case GROUND -> OpenGlOnVulkan.ground.record(cmd, (int) a[i++]);
                    case STAMP -> vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, a[i++], (int) a[i++]);
                    default -> throw new AssertionError("invalid scene packet " + op);
                }
            }
        }
    }
}
