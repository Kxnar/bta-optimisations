package dev.kxnar.bta.mesh;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ArrayBlockingQueue;

/**
 * Direct buffers that are used again and again. While a world loads there are hundreds of megabytes of meshes, which
 * would otherwise keep the garbage collector busy.
 */
final class MeshPacketPool {
    private MeshPacketPool() {}

    // One queue for each power of two.
    private static final int SMALLEST_SHIFT = 9;
    private static final int LARGEST_SHIFT = 17;
    /** How many bytes each queue may hold on to. */
    private static final int BYTES_PER_SIZE = 4 << 20;

    private static final int MOST_BUFFERS = 512;

    private static final ArrayBlockingQueue<?>[] QUEUES = new ArrayBlockingQueue[LARGEST_SHIFT - SMALLEST_SHIFT + 1];

    static {
        for (int i = 0; i < QUEUES.length; i++) {
            QUEUES[i] =
                    new ArrayBlockingQueue<ByteBuffer>(Math.min(MOST_BUFFERS, BYTES_PER_SIZE >> SMALLEST_SHIFT + i));
        }
    }

    @SuppressWarnings("unchecked")
    private static ArrayBlockingQueue<ByteBuffer> queue(int shift) {
        return (ArrayBlockingQueue<ByteBuffer>) QUEUES[shift - SMALLEST_SHIFT];
    }

    /** An empty buffer with at least this many bytes, in the byte order of this computer. */
    static ByteBuffer take(int size) {
        int shift = Math.max(SMALLEST_SHIFT, Integer.SIZE - Integer.numberOfLeadingZeros(size - 1));
        var buffer = shift > LARGEST_SHIFT ? null : queue(shift).poll();
        if (buffer != null) return buffer.clear();
        int capacity = shift > LARGEST_SHIFT ? size : 1 << shift;
        return ByteBuffer.allocateDirect(capacity).order(ByteOrder.nativeOrder());
    }

    static void give(ByteBuffer buffer) {
        int shift = Integer.numberOfTrailingZeros(buffer.capacity());
        if (buffer.capacity() != 1 << shift || shift < SMALLEST_SHIFT || shift > LARGEST_SHIFT) return;
        queue(shift).offer(buffer);
    }
}
