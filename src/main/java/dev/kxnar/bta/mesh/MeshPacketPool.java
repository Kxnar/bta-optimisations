package dev.kxnar.bta.mesh;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bounded pool of off-heap direct buffers for Vulkan terrain packets.
 * Keeps hundreds of MB of short-to-medium-lived packet payloads off the JVM GC heap.
 */
public final class MeshPacketPool {
    private static final int MIN_SHIFT = 9; // 512 B
    private static final int MAX_SHIFT = 17; // 128 KB
    private static final int BUCKETS = MAX_SHIFT - MIN_SHIFT + 1;
    private static final int[] CAPS = {512, 512, 512, 512, 256, 128, 64, 32, 16};

    @SuppressWarnings("unchecked")
    private static final ConcurrentLinkedQueue<ByteBuffer>[] POOL = new ConcurrentLinkedQueue[BUCKETS];

    private static final AtomicInteger[] COUNTS = new AtomicInteger[BUCKETS];

    static {
        for (int i = 0; i < BUCKETS; i++) {
            POOL[i] = new ConcurrentLinkedQueue<>();
            COUNTS[i] = new AtomicInteger();
        }
    }

    private MeshPacketPool() {}

    private static int bucket(int size) {
        if (size <= (1 << MIN_SHIFT)) return 0;
        int shift = 32 - Integer.numberOfLeadingZeros(size - 1);
        int idx = shift - MIN_SHIFT;
        return idx < BUCKETS ? idx : -1;
    }

    /** Returns a direct native-order buffer of at least {@code size} bytes, or null if oversized. */
    public static ByteBuffer take(int size) {
        int b = bucket(size);
        if (b < 0) return null;
        ByteBuffer buf = POOL[b].poll();
        if (buf != null) {
            COUNTS[b].decrementAndGet();
            buf.clear();
            return buf;
        }
        return ByteBuffer.allocateDirect(1 << (MIN_SHIFT + b)).order(ByteOrder.nativeOrder());
    }

    /** Returns a previously leased buffer to the pool (bounded so native memory stays small). */
    public static void give(ByteBuffer buf) {
        if (buf == null || !buf.isDirect()) return;
        int b = bucket(buf.capacity());
        if (b < 0 || buf.capacity() != (1 << (MIN_SHIFT + b))) return;
        if (COUNTS[b].get() < CAPS[b]) {
            COUNTS[b].incrementAndGet();
            POOL[b].offer(buf);
        }
    }
}
