package dev.kxnar.bta;

import java.util.Random;

/**
 * java.util.Random for one thread. The same numbers, without the atomic
 * exchange that every single draw costs there.
 */
public final class Dice extends Random {
    private static final long MULTIPLIER=0x5deece66dL,MASK=(1L<<48)-1;
    private long state;

    public Dice(long seed) { super(seed); }

    // Also called by the constructor of Random.
    @Override public void setSeed(long seed) {
        super.setSeed(seed);
        state=(seed^MULTIPLIER)&MASK;
    }

    @Override protected int next(int bits) {
        state=state*MULTIPLIER+0xb&MASK;
        return (int)(state>>>48-bits);
    }

    /** {@code y >= from - nextInt(3)}. Most of the time that does not depend on the number, only on drawing it. */
    boolean reaches(int y, int from) {
        int bits=draw();
        return y>=from || y>=from-2 && y>=from-bits%3;
    }

    /** {@code y <= to - nextInt(3)} */
    boolean within(int y, int to) {
        int bits=draw();
        return y<=to-2 || y<=to && y<=to-bits%3;
    }

    /** The bits that nextInt(3) settles on. */
    private int draw() {
        int bits;
        do bits=next(31); while (bits>=0x7ffffffe);
        return bits;
    }
}
