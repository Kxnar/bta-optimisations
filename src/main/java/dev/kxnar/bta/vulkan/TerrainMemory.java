package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.GpuMemory.MEGABYTE;
import static dev.kxnar.bta.vulkan.VulkanDevice.gpu;
import static dev.kxnar.bta.vulkan.VulkanDevice.need;
import static dev.kxnar.bta.vulkan.VulkanRenderer.submissions;

import dev.kxnar.bta.mesh.BufferSpaceAllocator;
import dev.kxnar.bta.mesh.MeshPacket;
import dev.kxnar.bta.threads.HelperThread;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

/**
 * One buffer in video memory with the meshes of all sections. The vertex shader reads it by itself, so sections do not
 * need buffers of their own, and one command can draw all of them.
 *
 * <p>If the processor can write to video memory, a mesh goes straight there. That is so with integrated graphics, and
 * with "resizable BAR" for others. Otherwise the GPU copies it.
 */
final class TerrainMemory {
    /** Meshes begin at a multiple of this. */
    static final int UNIT = 16;

    private static final int FIRST_SIZE = 64 * MEGABYTE;
    /** What an address can reach with the bits it has, see {@link TerrainRegions}. */
    private static final int MOST = 1 << 30;
    /** What a column of chunks takes. With 40 KB the buffer still had to grow in play at render distance 24. */
    private static final long BYTES_PER_COLUMN = 66_000;

    private GpuBuffer buffer;
    private final BufferSpaceAllocator space = new BufferSpaceAllocator(UNIT);

    /**
     * Space that no frame on the GPU reads any more, as the address in the lower and the size in the upper half, both in
     * units. A teleport leaves tens of thousands of these, so they are given back over several frames.
     */
    private final LongArrayList unused = new LongArrayList();
    /** The same for space that only the current submission may still read, and the number of that. */
    private LongArrayList freed;

    private long freedIn = -1;

    private long unusedBytes;
    private static final long NANOS_PER_FRAME = 250_000;

    private final ExecutorService thread = HelperThread.create("BTA terrain memory");
    /** A larger buffer that is being made. Drivers clear new memory, which takes too long for a frame. */
    private CompletableFuture<GpuBuffer> next;
    /** Whether to change over as soon as it is there, and not only when this one is full. */
    private boolean changeSoon;

    /** While the GPU copies the old buffer to the new one, how much of it, and since which submission. */
    private long copiedBytes, copying;

    void open() {
        buffer = gpu.memory.createLocalAndMapped(FIRST_SIZE);
    }

    void close() {
        buffer.free();
        thread.shutdown();
        if (next == null) return;
        var unneeded = next.join();
        if (unneeded != null) unneeded.free();
    }

    long buffer() {
        return buffer.id;
    }

    // ---- Meshes.

    /** Copies a mesh. Returns its address in units. */
    int put(MeshPacket packet) {
        int bytes = packet.units() * UNIT;
        long at = space.take(bytes);
        if (at + bytes > buffer.length && !unused.isEmpty()) {
            space.free(at, bytes);
            giveBackUnused(Long.MAX_VALUE);
            at = space.take(bytes);
        }
        boolean isFull = at + bytes > buffer.length;
        if (isFull || changeSoon && next.isDone()) grow(at + bytes);
        else if (isNearlyFull()) prepare(sizeAfter(buffer.length));

        // The GPU's copy of the old buffer would overwrite what is written below its end from here.
        if (buffer.mapped != null && at >= copiedBytes) {
            buffer.mapped.put((int) at, packet.data(), 0, packet.data().remaining());
        } else {
            int from = submissions.reserve(bytes, UNIT);
            submissions.data().put(from, packet.data(), 0, packet.data().remaining());
            BufferCopies.add(submissions.uploads().id, buffer.id, from, at, bytes);
        }
        return (int) (at / UNIT);
    }

    /** The space can be used again once the GPU is done with the current frame. */
    void free(int address, int units) {
        if (freedIn != submissions.number()) {
            freedIn = submissions.number();
            var list = freed = new LongArrayList();
            submissions.whenDone(() -> addUnused(list));
        }
        freed.add((long) units << 32 | address);
    }

    private void addUnused(LongArrayList ranges) {
        unused.addAll(ranges);
        for (int i = 0; i < ranges.size(); i++) unusedBytes += (ranges.getLong(i) >>> 32) * UNIT;
    }

    /** Has to be called in every frame. */
    void tidyUp() {
        giveBackUnused(NANOS_PER_FRAME);
    }

    private void giveBackUnused(long nanos) {
        if (unusedBytes == space.used()) {
            // All of it, as after a change of the render distance.
            space.clear();
            unused.clear();
            unusedBytes = 0;
            return;
        }
        long start = System.nanoTime();
        while (!unused.isEmpty()) {
            long range = unused.popLong();
            long bytes = (range >>> 32) * UNIT;
            unusedBytes -= bytes;
            space.free((range & 0xffffffffL) * UNIT, bytes);
            // Looking at the clock takes about as long as this does.
            if (unused.size() % 32 == 0 && System.nanoTime() - start > nanos) return;
        }
    }

    // ---- Size.

    private static int sizeAfter(int size) {
        // Integrated graphics shares the memory with the game, so this goes in smaller steps there.
        boolean small = !gpu.isDiscrete && size >= 128 * MEGABYTE;
        return (int) Math.min(MOST, small ? size + 64L * MEGABYTE : size * 2L);
    }

    private boolean isNearlyFull() {
        if (next != null || !unused.isEmpty()) return false;
        return space.top() > buffer.length / 16 * 15L || space.used() > buffer.length / 8 * 7L;
    }

    /** Makes room for a view of this many columns before they come. Growing while a world loads costs many frames. */
    void expect(int columns) {
        int size = buffer.length;
        while (size < MOST && size < columns * BYTES_PER_COLUMN) size = sizeAfter(size);
        if (size == buffer.length || next != null) return;
        changeSoon = true;
        prepare(size);
    }

    private static long most() {
        return Math.min(MOST, Integer.toUnsignedLong(gpu.largestStorageBuffer));
    }

    private void prepare(int size) {
        if (size <= most()) next = CompletableFuture.supplyAsync(() -> allocate(size), thread);
    }

    private static GpuBuffer allocate(int size) {
        try {
            var made = gpu.memory.createLocalAndMapped(size);
            // Otherwise the game thread has to wait for the memory page by page.
            if (made.mapped != null) for (int page = 0; page < size; page += 4096) made.mapped.put(page, (byte) 0);
            return made;
        } catch (RuntimeException outOfMemory) {
            // If there is still not enough when it is needed, grow() reports it.
            return null;
        }
    }

    private void grow(long bytes) {
        need(bytes <= most(), "terrain needs " + bytes + " bytes");
        var larger = next == null ? null : next.join();
        next = null;
        changeSoon = false;
        if (larger != null && larger.length < bytes) {
            larger.free();
            larger = null;
        }
        if (larger == null && buffer.length >= bytes) return;
        if (larger == null)
            larger = gpu.memory.createLocalAndMapped(
                    (int) Math.min(MOST, Math.max(buffer.length * 2L, (bytes + MEGABYTE - 1) & -MEGABYTE)));

        var old = buffer;
        buffer = larger;
        int used = (int) Math.min(old.length, space.top());
        if (used > 0) {
            BufferCopies.finish();
            BufferCopies.add(old.id, buffer.id, 0, 0, used);
            BufferCopies.finish();
            long submission = copying = submissions.number();
            copiedBytes = used;
            submissions.whenDone(() -> {
                if (copying == submission) copiedBytes = 0;
            });
        }
        // Earlier frames still read the old one.
        submissions.whenDone(old::free);
    }
}
