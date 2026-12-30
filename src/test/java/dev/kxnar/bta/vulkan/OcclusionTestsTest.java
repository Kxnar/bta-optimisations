package dev.kxnar.bta.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.IntBuffer;
import org.junit.jupiter.api.Test;

class OcclusionTestsTest {
    @Test
    void updatesWasSeenBitsAcrossMultipleWords() {
        var tests = new OcclusionTests();
        long[] wasSeen = new long[4];
        // Mark mesh 70 as previously seen so we verify clearing as well as setting.
        wasSeen[70 >>> 6] |= 1L << 70;

        // Box 0: meshes 0 and 65 (visible)
        tests.askAbout(0);
        tests.askAbout(65);
        tests.add(0, 0, 0, 16, 16, 16, 0, 2);

        // Box 1..32: filler boxes
        for (int b = 1; b < 35; b++) tests.add(0, 0, 0, 16, 16, 16, 0, 0);

        // Box 35: mesh 70 (hidden -> must clear bit 70)
        tests.askAbout(70);
        tests.add(0, 0, 0, 16, 16, 16, 0, 0);

        // Box 36: mesh 130 (visible -> must set bit 130 in word 2)
        tests.askAbout(130);
        tests.add(0, 0, 0, 16, 16, 16, 0, 0);

        IntBuffer buffer = IntBuffer.allocate(OcclusionTests.ANSWER_WORDS + 10);
        int from = 5;
        buffer.put(from, 1); // box 0 visible
        buffer.put(from + 1, 1 << (36 - 32)); // box 36 visible, box 35 hidden

        tests.readAnswers(buffer, from, wasSeen);

        assertTrue((wasSeen[0] & 1L) != 0, "mesh 0 should be visible");
        assertTrue((wasSeen[65 >>> 6] & (1L << 65)) != 0, "mesh 65 should be visible");
        assertFalse((wasSeen[70 >>> 6] & (1L << 70)) != 0, "mesh 70 should be cleared");
        assertTrue((wasSeen[130 >>> 6] & (1L << 130)) != 0, "mesh 130 should be visible");
        assertEquals(37, tests.count);
    }

    @Test
    void readsAnswerBitsAcrossWordsAndGrowsMeshTable() {
        var tests = new OcclusionTests();
        int boxes = OcclusionTests.MAX_BOXES;
        for (int i = 0; i < boxes; i++) {
            tests.askAbout(i * 2);
            tests.add(0, 0, 0, 16, 16, 16, 0, 0);
        }
        assertEquals(boxes, tests.count);

        int words = (boxes + 31) >>> 5;
        var buffer = IntBuffer.allocate(words + 8);
        for (int i = 0; i < boxes; i += 3) {
            int offset = 4 + (i >>> 5);
            buffer.put(offset, buffer.get(offset) | (1 << (i & 31)));
        }

        long[] seen = new long[(boxes * 2 + 63) / 64];
        seen[0] = 1L << 2; // Should be cleared when box 1's bit is 0.
        tests.readAnswers(buffer, 4, seen);

        for (int i = 0; i < boxes; i++) {
            int mesh = i * 2;
            assertEquals(i % 3 == 0, (seen[mesh >>> 6] & (1L << mesh)) != 0, "box " + i);
        }
    }
}
