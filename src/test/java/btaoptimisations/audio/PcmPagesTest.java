package btaoptimisations.audio;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** Collecting the decoded parts of a sound. */
class PcmPagesTest {
    @Test
    void packetBufferIsReusedAndCleared() {
        byte[] first = PcmPages.packet(8192);
        Arrays.fill(first, (byte) 41);
        assertSame(first, PcmPages.packet(8192));
        assertArrayEquals(new byte[8192], first);
        assertNotSame(first, PcmPages.packet(8193));
    }

    @Test
    void unusuallyLargePacketsAreNotKept() {
        assertNotSame(PcmPages.packet(262145), PcmPages.packet(262145));
    }

    @Test
    void noOutputDiffersFromEmptyOutput() {
        var pages = new PcmPages();
        pages.add(null);
        assertEquals(-1, pages.length());
        assertNull(pages.join());
        pages.add(new byte[0]);
        assertEquals(0, pages.length());
        assertEquals(0, pages.join().length);
    }

    @Test
    void joinsPagesInOrder() {
        var pages = new PcmPages();
        pages.add(new byte[] {1, 2});
        pages.add(null);
        pages.add(new byte[] {3});
        assertArrayEquals(new byte[] {1, 2, 3}, pages.join());
    }
}
