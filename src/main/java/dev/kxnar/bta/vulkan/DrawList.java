package dev.kxnar.bta.vulkan;

import java.util.Arrays;

/** Draws of quads from one buffer, in the form in which the GPU reads them: as VkDrawIndexedIndirectCommand. */
final class DrawList {
    /** Ints per draw, and which one is which. */
    static final int WORDS = 5;

    private static final int INDEX_COUNT = 0, INSTANCE_COUNT = 1, FIRST_INDEX = 2, FIRST_VERTEX = 3, FIRST_INSTANCE = 4;

    static final int BYTES = WORDS * Integer.BYTES;

    int[] words = new int[WORDS * 1024];
    /** In draws. */
    int count;

    void clear() {
        count = 0;
    }

    /**
     * @param instance see {@link TerrainRegions}
     * @param visible see {@link #setVisible}
     */
    void add(int firstQuad, int quads, int instance, boolean visible) {
        while (quads > 0) {
            int quadsInDraw = Math.min(quads, DrawCalls.MAX_QUADS);
            int draw = count * WORDS;
            if (draw == words.length) words = Arrays.copyOf(words, draw * 2);
            words[draw + INDEX_COUNT] = quadsInDraw * DrawCalls.VERTICES_PER_FACE;
            words[draw + INSTANCE_COUNT] = visible ? 1 : 0;
            words[draw + FIRST_INDEX] = 0;
            words[draw + FIRST_VERTEX] = firstQuad * 4;
            words[draw + FIRST_INSTANCE] = instance;
            count++;
            firstQuad += quadsInDraw;
            quads -= quadsInDraw;
        }
    }

    int instance(int draw) {
        return words[draw * WORDS + FIRST_INSTANCE];
    }

    /** Whether the GPU should draw this. With no instances, a draw stays in the list and does nothing. */
    void setVisible(int draw, boolean visible) {
        words[draw * WORDS + INSTANCE_COUNT] = visible ? 1 : 0;
    }

    /** Copies the draws of another list, and makes all of them visible. */
    void copyAll(DrawList other) {
        count = other.count;
        words = Arrays.copyOf(other.words, other.words.length);
        for (int draw = 0; draw < count; draw++) setVisible(draw, true);
    }

    /** Where the int that {@link #setVisible} changes is, from the start of the list. */
    static int visibilityIndex(int draw) {
        return draw * WORDS + INSTANCE_COUNT;
    }
}
