package dev.kxnar.bta.mesh;

import java.util.Arrays;

/**
 * The different quads of one section, apart from which block they belong to and how they are lit. Most quads repeat one
 * of these: the side of a stone block looks the same everywhere.
 *
 * <p>This is a hash table, and its hash has to be fast, as every quad of a new mesh looks for itself here. If a template
 * is not found, it is simply there twice.
 */
final class QuadTemplates {
    /** Ints per template, and per corner of it. */
    static final int WORDS = 32, CORNER_WORDS = 8;

    private static final int TRIES = 6;
    private static final int SLOT_BITS = 11;

    /** All templates one after the other. */
    int[] words = new int[256 * WORDS];

    int count;
    /** What {@link #add} was given. */
    private byte[] runs = new byte[256];

    private int[] flags = new int[256];

    /** The number of the template in each slot, which counts if it was put there since the last {@link #clear}. */
    private final int[] numbers = new int[1 << SLOT_BITS], filledIn = new int[1 << SLOT_BITS];

    private int round;
    /** Where the last {@link #find} would have liked to find it, or -1. */
    private int freeSlot;

    void clear() {
        count = 0;
        if (++round == 0) {
            Arrays.fill(filledIn, 0);
            round = 1;
        }
    }

    /** The number of an equal template, or -1. */
    int find(int[] template) {
        int slot = hash(template) >>> Integer.SIZE - SLOT_BITS;
        for (int i = 0; i < TRIES; i++, slot = slot + 1 & numbers.length - 1) {
            if (filledIn[slot] != round) {
                freeSlot = slot;
                return -1;
            }
            int number = numbers[slot], start = number * WORDS;
            if (Arrays.equals(words, start, start + WORDS, template, 0, WORDS)) return number;
        }
        freeSlot = -1;
        return -1;
    }

    private static int hash(int[] template) {
        int hash = 0;
        // Sums of products, because the processor can work on all of them at once.
        for (int corner = 0; corner < WORDS; corner += CORNER_WORDS) {
            hash = hash * 0x01000193
                    + (template[corner] * 0x9e3779b1
                            + template[corner + 1] * 0x85ebca77
                            + template[corner + 2] * 0xc2b2ae3d
                            + template[corner + 3] * 0x27d4eb2f
                            + template[corner + 4] * 0x165667b1
                            + template[corner + 5] * 0x2545f491
                            + template[corner + 6] * 0x6c8e9cf5);
        }
        return (hash ^ hash >>> 15) * 0x9e3779b9;
    }

    /** Only right after {@link #find} has not found it. Returns its number. */
    int add(int[] template, int run, int flag) {
        int number = count++;
        if (number == runs.length) {
            runs = Arrays.copyOf(runs, number * 2);
            flags = Arrays.copyOf(flags, number * 2);
            words = Arrays.copyOf(words, number * 2 * WORDS);
        }
        System.arraycopy(template, 0, words, number * WORDS, WORDS);
        runs[number] = (byte) run;
        flags[number] = flag;
        if (freeSlot >= 0) {
            numbers[freeSlot] = number;
            filledIn[freeSlot] = round;
        }
        return number;
    }

    int run(int number) {
        return runs[number];
    }

    /** Writes the flags into the last int of each corner. Nothing can be found after that. */
    void addFlags() {
        for (int number = 0; number < count; number++) {
            for (int word = CORNER_WORDS - 1; word < WORDS; word += CORNER_WORDS) {
                words[number * WORDS + word] = flags[number];
            }
        }
    }
}
