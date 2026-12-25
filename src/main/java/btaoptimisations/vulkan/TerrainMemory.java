package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.GpuMemory.MEGABYTE;
import static btaoptimisations.vulkan.VulkanDevice.gpu;
import static btaoptimisations.vulkan.VulkanDevice.need;
import static btaoptimisations.vulkan.VulkanRenderer.submissions;

import btaoptimisations.mesh.BufferSpaceAllocator;
import btaoptimisations.mesh.MeshPacket;
import btaoptimisations.threads.HelperThread;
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

    private static final int PAGE_BYTES = 4096;
    private static final int FIRST_SIZE = 64 * MEGABYTE;
    /** The 26 bits for an address in {@link TerrainRegions} reach 2^26 units of 16 bytes. */
    private static final int MAX_SIZE = 1 << 30;
    /** What a column of chunks takes. With 40 KB the buffer still had to grow in play at render distance 24. */
    private static final long BYTES_PER_COLUMN = 66_000;

    private GpuBuffer buffer;
    private final BufferSpaceAllocator space = new BufferSpaceAllocator(UNIT);

    /**
     * Space that no frame on the GPU reads any more. Bits 0-31 of each number are its address and bits 32-63 its size,
     * both in units. A teleport leaves tens of thousands of these, so they are given back over several frames.
     */
    private final LongArrayList unused = new LongArrayList();

    private long unusedBytes;
    private static final long NANOS_PER_FRAME = 250_000;

    /** The same for space that the submission with the number {@link #freedIn} may still read. */
    private LongArrayList freed;

    private long freedIn = -1;

    private final ExecutorService thread = HelperThread.create("BTA terrain memory");
    /** A larger buffer that is being made. Drivers clear new memory, which takes too long for a frame. */
    private CompletableFuture<GpuBuffer> nextBuffer;
    /** Whether to use it as soon as it is there, and not only when this one is full. */
    private boolean switchWhenReady;

    /** How much of the old buffer the GPU is still copying to the new one, or 0, and in which submission. */
    private long copiedBytes, copySubmission;

    void open() {
        buffer = gpu.memory.createLocalAndMapped(FIRST_SIZE);
    }

    void close() {
        buffer.free();
        thread.shutdown();
        if (nextBuffer == null) return;
        var unneeded = nextBuffer.join();
        if (unneeded != null) unneeded.free();
    }

    long buffer() {
        return buffer.id;
    }

    // ---- Meshes.

    /** Copies a mesh. Returns its address in units. */
    int put(MeshPacket packet) {
        int bytes = packet.units() * UNIT;
        long start = space.take(bytes);
        if (start + bytes > buffer.length && !unused.isEmpty()) {
            space.free(start, bytes);
            giveBackUnused(Long.MAX_VALUE);
            start = space.take(bytes);
        }
        boolean isFull = start + bytes > buffer.length;
        if (isFull || switchWhenReady && nextBuffer.isDone()) grow(start + bytes);
        else if (isNearlyFull()) prepare(sizeAfter(buffer.length));

        // The GPU's copy of the old buffer would overwrite what is written below its end from here.
        if (buffer.mapped != null && start >= copiedBytes) {
            buffer.mapped.put((int) start, packet.data(), 0, packet.data().remaining());
        } else {
            int upload = submissions.reserve(bytes, UNIT);
            submissions.data().put(upload, packet.data(), 0, packet.data().remaining());
            BufferCopies.add(submissions.uploads().id, buffer.id, upload, start, bytes);
        }
        return (int) (start / UNIT);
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
        boolean growsSlowly = !gpu.isDiscrete && size >= 128 * MEGABYTE;
        return (int) Math.min(MAX_SIZE, growsSlowly ? size + 64L * MEGABYTE : size * 2L);
    }

    private boolean isNearlyFull() {
        if (nextBuffer != null || !unused.isEmpty()) return false;
        return space.top() > buffer.length / 16 * 15L || space.used() > buffer.length / 8 * 7L;
    }

    /** Makes room for a view of this many columns before they come. Growing while a world loads costs many frames. */
    void expect(int columns) {
        int size = buffer.length;
        while (size < MAX_SIZE && size < columns * BYTES_PER_COLUMN) size = sizeAfter(size);
        if (size == buffer.length || nextBuffer != null) return;
        switchWhenReady = true;
        prepare(size);
    }

    private static long maxSize() {
        return Math.min(MAX_SIZE, Integer.toUnsignedLong(gpu.maxStorageBufferBytes));
    }

    private void prepare(int size) {
        if (size <= maxSize()) nextBuffer = CompletableFuture.supplyAsync(() -> allocate(size), thread);
    }

    private static GpuBuffer allocate(int size) {
        try {
            var newBuffer = gpu.memory.createLocalAndMapped(size);
            // Otherwise the game thread has to wait for the memory page by page.
            if (newBuffer.mapped != null) {
                for (int page = 0; page < size; page += PAGE_BYTES) newBuffer.mapped.put(page, (byte) 0);
            }
            return newBuffer;
        } catch (RuntimeException outOfMemory) {
            // If there is still not enough when it is needed, grow() reports it.
            return null;
        }
    }

    private void grow(long neededBytes) {
        need(neededBytes <= maxSize(), "terrain needs " + neededBytes + " bytes");
        var larger = nextBuffer == null ? null : nextBuffer.join();
        nextBuffer = null;
        switchWhenReady = false;
        if (larger != null && larger.length < neededBytes) {
            larger.free();
            larger = null;
        }
        if (larger == null && buffer.length >= neededBytes) return;
        if (larger == null) {
            // Rounded up to whole megabytes. A megabyte is 2^20, so -MEGABYTE is an int whose lowest 20 bits are zero.
            long roundedUp = (neededBytes + MEGABYTE - 1) & -MEGABYTE;
            larger = gpu.memory.createLocalAndMapped((int) Math.min(MAX_SIZE, Math.max(buffer.length * 2L, roundedUp)));
        }

        var old = buffer;
        buffer = larger;
        int used = (int) Math.min(old.length, space.top());
        if (used > 0) {
            BufferCopies.finish();
            BufferCopies.add(old.id, buffer.id, 0, 0, used);
            BufferCopies.finish();
            long submission = copySubmission = submissions.number();
            copiedBytes = used;
            submissions.whenDone(() -> {
                if (copySubmission == submission) copiedBytes = 0;
            });
        }
        submissions.whenDone(old::free);
    }
}
