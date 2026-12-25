package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.*;

import java.nio.ByteBuffer;

/** Reuse small immediate streams (glyphs, GUI, particles and uniform blocks).
 * A tag is a hint only. Compare every source byte on CPU, including padding.
 * Never rewrite a slot already referenced by a draw in this submission. */
final class SmallStreamCache {
    static final int PAGE = 1024, COUNT = 256;
    static final int BYTES = Boolean.getBoolean("btaopt.disable.streamCache") ? 0 : PAGE * COUNT;

    private static final class Entry {
        final ByteBuffer copy = ByteBuffer.allocate(PAGE);
        long used = -1;
        int stride = -1;
    }

    private final Entry[] pages = new Entry[COUNT];
    long saved, hits;

    int store(ByteBuffer source, int from, int n, int stride, int bytes) {
        if (n < 16 || n > PAGE || bytes > PAGE || gpu.alignment > PAGE) return -1;
        int key = n * 31 + source.getInt(from);
        key = key * 31 + source.getInt(from + n / 2);
        key = key * 31 + source.getInt(from + n - 4);
        int slot = (key * 0x9e3779b9) >>> 24;
        Entry page = pages[slot];
        if (page == null) pages[slot] = page = new Entry();
        int offset = slot * PAGE;
        if (page.stride == stride && page.copy.limit() == n) {
            int limit = source.limit(), position = source.position();
            boolean same;
            try {
                same = page.copy.equals(source.limit(from + n).position(from));
            } finally {
                source.limit(limit).position(position);
            }
            if (same) {
                page.used = gpu.sent;
                saved += bytes;
                hits++;
                return offset;
            }
        }
        if (page.used == gpu.sent) return -1;
        page.copy.clear().put(0, source, from, n).limit(n);
        page.used = gpu.sent;
        page.stride = stride;
        gpu.upload += bytes;
        return ~offset;
    }
}
