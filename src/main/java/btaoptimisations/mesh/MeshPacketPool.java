package btaoptimisations.mesh;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ArrayBlockingQueue;

/**
 * Direct buffers to use again. A loading world makes hundreds of megabytes of meshes, which would keep the garbage
 * collector busy.
 */
final class MeshPacketPool {
    private MeshPacketPool() {}

    /** There is one queue per power of two, from 512 bytes to 128 KB. A "shift" is the exponent. */
    private static final int SMALLEST_SHIFT = 9;

    private static final int LARGEST_SHIFT = 17;
    private static final int BYTES_PER_QUEUE = 4 << 20;

    private static final int MAX_BUFFERS = 512;

    private static final ArrayBlockingQueue<?>[] QUEUES = new ArrayBlockingQueue[LARGEST_SHIFT - SMALLEST_SHIFT + 1];

    static {
        for (int i = 0; i < QUEUES.length; i++) {
            QUEUES[i] =
                    new ArrayBlockingQueue<ByteBuffer>(Math.min(MAX_BUFFERS, BYTES_PER_QUEUE >> SMALLEST_SHIFT + i));
        }
    }

    @SuppressWarnings("unchecked")
    private static ArrayBlockingQueue<ByteBuffer> queue(int shift) {
        return (ArrayBlockingQueue<ByteBuffer>) QUEUES[shift - SMALLEST_SHIFT];
    }

    /** An empty buffer with at least this many bytes, in the byte order of this computer. */
    static ByteBuffer take(int size) {
        // The exponent of the next power of two. For 600: 599 has 10 bits, so 2^10 = 1024.
        int shift = Math.max(SMALLEST_SHIFT, Integer.SIZE - Integer.numberOfLeadingZeros(size - 1));
        var buffer = shift > LARGEST_SHIFT ? null : queue(shift).poll();
        if (buffer != null) return buffer.clear();
        int capacity = shift > LARGEST_SHIFT ? size : 1 << shift;
        return ByteBuffer.allocateDirect(capacity).order(ByteOrder.nativeOrder());
    }

    static void give(ByteBuffer buffer) {
        int shift = Integer.numberOfTrailingZeros(buffer.capacity());
        boolean isPowerOfTwo = buffer.capacity() == 1 << shift;
        if (!isPowerOfTwo || shift < SMALLEST_SHIFT || shift > LARGEST_SHIFT) return;
        queue(shift).offer(buffer);
    }
}
