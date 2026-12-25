package dev.kxnar.bta.vulkan;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** Private host staging pages. No slot, mapped buffer or client view ever
 * returns to the pool. A borrower overwrites its entire logical range. */
final class UploadPool {
    private static final int FIRST = 6, LAST = 18, WAYS = 4;
    private final ByteBuffer[][] free = new ByteBuffer[LAST - FIRST + 1][WAYS];
    private final int[] size = new int[free.length];
    private long hits, misses, avoided;

    ByteBuffer take(int bytes) {
        int power = Math.max(FIRST, 32 - Integer.numberOfLeadingZeros(bytes - 1));
        if (power <= LAST) {
            int group = power - FIRST;
            if (size[group] != 0) {
                int i = --size[group];
                var out = free[group][i];
                free[group][i] = null;
                hits++;
                avoided += out.capacity();
                return out.clear().order(ByteOrder.nativeOrder());
            }
        }
        misses++;
        return ByteBuffer.allocateDirect(power > LAST ? bytes : 1 << power).order(ByteOrder.nativeOrder());
    }

    void release(ByteBuffer b) {
        int capacity = b.capacity(), group = Integer.numberOfTrailingZeros(capacity) - FIRST;
        if (group < 0 || group >= size.length || capacity != (1 << (FIRST + group)) || size[group] == WAYS) return;
        free[group][size[group]++] = b;
    }

    void close() {
        for (int i = 0; i < free.length; i++) {
            Arrays.fill(free[i], null);
            size[i] = 0;
        }
        System.out.println("UPLOAD_POOL hits=" + hits + " misses=" + misses + " reused_bytes=" + avoided);
    }
}
