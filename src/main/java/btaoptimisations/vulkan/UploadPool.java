package btaoptimisations.vulkan;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;

/**
 * Memory for the contents of {@link OpenGlBuffer}s that the game replaces all the time. A new direct buffer costs far
 * more than what BTA writes into it for a few letters of text. Only for the game thread.
 */
final class UploadPool {
    private static final int SMALLEST_SHIFT = 6, LARGEST_SHIFT = 18;
    private static final int MAX_PER_SIZE = 4;

    /** Unused memory. That with 2^shift bytes is at index shift. */
    private final ArrayDeque<ByteBuffer>[] unused;

    @SuppressWarnings("unchecked")
    UploadPool() {
        unused = new ArrayDeque[LARGEST_SHIFT + 1];
        for (int shift = SMALLEST_SHIFT; shift <= LARGEST_SHIFT; shift++) unused[shift] = new ArrayDeque<>();
    }

    /** Returns at least this many bytes, with whatever was in them before. */
    ByteBuffer take(int bytes) {
        // The power of two that has room for all bytes. 99 is a number of 7 bits, so 100 bytes get 2^7 = 128.
        int shift = Math.max(SMALLEST_SHIFT, Integer.SIZE - Integer.numberOfLeadingZeros(bytes - 1));
        if (shift > LARGEST_SHIFT) return allocate(bytes);
        var memory = unused[shift].pollLast();
        return memory != null ? memory.clear() : allocate(1 << shift);
    }

    private static ByteBuffer allocate(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }

    /** Nobody may use the memory any more. */
    void give(ByteBuffer memory) {
        // The reverse: 128 ends in 7 zeros. A size that is no power of two does not come out the same again.
        int shift = Integer.numberOfTrailingZeros(memory.capacity());
        boolean isOurSize = memory.capacity() == 1 << shift && shift >= SMALLEST_SHIFT && shift <= LARGEST_SHIFT;
        if (isOurSize && unused[shift].size() < MAX_PER_SIZE) unused[shift].addLast(memory);
    }
}
