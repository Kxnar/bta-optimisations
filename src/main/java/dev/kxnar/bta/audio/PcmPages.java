package dev.kxnar.bta.audio;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * Collects the packets of a decoded sound and joins them once at the end. In this library, null means that there
 * was no sound at all, which is not the same as a sound without content.
 */
public final class PcmPages {
    private static final ThreadLocal<byte[]> PACKET = new ThreadLocal<>();

    /**
     * An array for the decoder to put a packet into, all zeros. It always copies what it needs out of it, so each
     * thread can use the same one again. The call to this is added by {@link PacketBufferRewriter}.
     */
    public static byte[] packet(int length) {
        if (length < 0 || length > 256 << 10) return new byte[length];
        byte[] bytes = PACKET.get();
        if (bytes == null || bytes.length != length) PACKET.set(bytes = new byte[length]);
        else Arrays.fill(bytes, (byte) 0);
        return bytes;
    }

    private final ArrayList<byte[]> pages = new ArrayList<>();
    private int size;
    private boolean present;

    public void add(byte[] page) {
        if (page == null) return;
        present = true;
        if (page.length == 0) return;
        size = Math.addExact(size, page.length);
        pages.add(page);
    }

    public int length() {
        return present ? size : -1;
    }

    public byte[] join() {
        if (!present) return null;
        if (pages.size() == 1) return pages.get(0);
        byte[] result = new byte[size];
        int offset = 0;
        for (byte[] page : pages) {
            System.arraycopy(page, 0, result, offset, page.length);
            offset += page.length;
        }
        return result;
    }
}
