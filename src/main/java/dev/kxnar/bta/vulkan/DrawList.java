package dev.kxnar.bta.vulkan;

import java.util.Arrays;

/** Draws of quads from one buffer, in the form in which the GPU reads them: as VkDrawIndexedIndirectCommand. */
final class DrawList {
    /** Ints per draw: the number of indices, the number of instances, the first index, the first vertex and instance. */
    static final int WORDS = 5;

    static final int BYTES = WORDS * Integer.BYTES;
    private static final int INSTANCES = 1, INSTANCE = 4;

    int[] words = new int[WORDS * 1024];
    /** The number of draws. */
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
            int part = Math.min(quads, DrawCalls.MOST_QUADS);
            int at = count * WORDS;
            if (at == words.length) words = Arrays.copyOf(words, at * 2);
            words[at] = part * DrawCalls.VERTICES_PER_FACE;
            words[at + INSTANCES] = visible ? 1 : 0;
            words[at + 2] = 0;
            words[at + 3] = firstQuad * 4;
            words[at + INSTANCE] = instance;
            count++;
            firstQuad += part;
            quads -= part;
        }
    }

    int instance(int draw) {
        return words[draw * WORDS + INSTANCE];
    }

    /** Whether the GPU should draw this. With no instances, a draw stays in the list and does nothing. */
    void setVisible(int draw, boolean visible) {
        words[draw * WORDS + INSTANCES] = visible ? 1 : 0;
    }

    /** The same draws as in another list, and all of them are visible. */
    void copyAll(DrawList other) {
        count = other.count;
        words = Arrays.copyOf(other.words, other.words.length);
        for (int draw = 0; draw < count; draw++) setVisible(draw, true);
    }

    /** Where the number of instances of a draw is, in ints from the start of the list. */
    static int visibilityOf(int draw) {
        return draw * WORDS + INSTANCES;
    }
}
