package dev.kxnar.bta.vulkan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class DrawListTest {
    private final DrawList list = new DrawList();

    private int[] draw(int number) {
        return Arrays.copyOfRange(list.words, number * DrawList.WORDS, (number + 1) * DrawList.WORDS);
    }

    @Test
    void writesWhatTheGpuReads() {
        list.add(10, 3, 7, true);
        list.add(20, 1, 8, false);
        assertArrayEquals(new int[] {18, 1, 0, 40, 7}, draw(0));
        assertArrayEquals(new int[] {6, 0, 0, 80, 8}, draw(1));
        assertEquals(8, list.instance(1));
    }

    @Test
    void splitsWhatIsTooMuchForOneDraw() {
        list.add(0, DrawCalls.MAX_QUADS + 5, 1, true);
        assertEquals(2, list.count);
        assertEquals(5 * DrawCalls.VERTICES_PER_FACE, draw(1)[0]);
        assertEquals(DrawCalls.MAX_QUADS * 4, draw(1)[3]);
    }

    @Test
    void aCopyShowsEverything() {
        for (int i = 0; i < 3000; i++) list.add(i, 1, i, false);
        var copy = new DrawList();
        copy.copyAll(list);
        assertEquals(3000, copy.count);
        assertEquals(1, copy.words[DrawList.visibilityIndex(2999)]);
        assertEquals(0, list.words[DrawList.visibilityIndex(2999)]);
    }
}
