package btaoptimisations.mesh;

import java.util.Arrays;

/**
 * The different quads of one section, not counting their position and light. Most quads repeat: the side of a stone block
 * looks the same everywhere, so it is stored once as a template.
 *
 * <p>This is a hash table with open addressing. It gives up after a few tries and then stores a template twice, which only
 * wastes a little space.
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

    /**
     * The template in each slot of the hash table, and the round in which it was put there. A slot from an earlier round is
     * empty. So to clear the table, start a new round instead of writing 2048 zeros.
     */
    private final int[] numbers = new int[1 << SLOT_BITS], roundOf = new int[1 << SLOT_BITS];

    private int round;
    /** Where {@link #add} can put the template that {@link #find} did not find, or -1. */
    private int freeSlot;

    void clear() {
        count = 0;
        boolean isOverflow = ++round == 0;
        if (isOverflow) {
            Arrays.fill(roundOf, 0);
            round = 1;
        }
    }

    /** The number of an equal template, or -1. */
    int find(int[] template) {
        // The upper bits of a product are the best mixed ones.
        int slot = hash(template) >>> Integer.SIZE - SLOT_BITS;
        for (int i = 0; i < TRIES; i++, slot = slot + 1 & numbers.length - 1) {
            if (roundOf[slot] != round) {
                freeSlot = slot;
                return -1;
            }
            int number = numbers[slot], start = number * WORDS;
            if (Arrays.equals(words, start, start + WORDS, template, 0, WORDS)) return number;
        }
        freeSlot = -1;
        return -1;
    }

    /**
     * The usual hash in a loop, {@code hash * 31 + next}, has to wait for each step before the next. A sum of products lets
     * the processor do them all at once. The numbers are large, odd and from well-known hash functions. There is nothing
     * else to them. The last int of a corner is always 0 here.
     */
    private static int hash(int[] template) {
        int hash = 0;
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
            roundOf[freeSlot] = round;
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
