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
        while (quads > DrawCalls.MAX_QUADS) {
            addDraw(firstQuad, DrawCalls.MAX_QUADS, instance, visible);
            firstQuad += DrawCalls.MAX_QUADS;
            quads -= DrawCalls.MAX_QUADS;
        }
        if (quads > 0) addDraw(firstQuad, quads, instance, visible);
    }

    private void addDraw(int firstQuad, int quads, int instance, boolean visible) {
        int draw = count * WORDS;
        int[] w = words;
        if (draw == w.length) w = words = Arrays.copyOf(w, draw * 2);
        w[draw + INDEX_COUNT] = quads * DrawCalls.VERTICES_PER_FACE;
        w[draw + INSTANCE_COUNT] = visible ? 1 : 0;
        w[draw + FIRST_INDEX] = 0;
        w[draw + FIRST_VERTEX] = firstQuad * 4;
        w[draw + FIRST_INSTANCE] = instance;
        count++;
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
}
