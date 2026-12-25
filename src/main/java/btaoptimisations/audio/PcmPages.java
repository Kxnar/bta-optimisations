package btaoptimisations.audio;

import java.util.ArrayList;
import java.util.Arrays;

/** Collects the packets of a decoded sound and joins them once at the end. */
public final class PcmPages {
    private static final int MAX_KEPT = 256 << 10;
    private static final ThreadLocal<byte[]> PACKET = new ThreadLocal<>();

    /**
     * An array of zeros for the decoder to put a packet into. The next call on this thread returns the same array, which is
     * fine because the decoder always copies the packet out of it. {@link PacketBufferRewriter} adds the call.
     */
    public static byte[] packet(int length) {
        if (length < 0 || length > MAX_KEPT) return new byte[length];
        byte[] bytes = PACKET.get();
        if (bytes == null || bytes.length != length) PACKET.set(bytes = new byte[length]);
        else Arrays.fill(bytes, (byte) 0);
        return bytes;
    }

    private final ArrayList<byte[]> pages = new ArrayList<>();
    private int size;
    /** The sound library tells an empty sound from no sound at all, which is null. */
    private boolean hasSound;

    public void add(byte[] page) {
        if (page == null) return;
        hasSound = true;
        if (page.length == 0) return;
        size = Math.addExact(size, page.length);
        pages.add(page);
    }

    /** -1 if there is no sound. */
    public int length() {
        return hasSound ? size : -1;
    }

    /** Null if there is no sound. */
    public byte[] join() {
        if (!hasSound) return null;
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
