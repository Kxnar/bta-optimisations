package dev.kxnar.bta.pacing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Ticks that a long frame has missed: all of them happen, but not all at once. */
class TickBacklogTest {
    /** What is owed is the same for the whole game, so nothing may be left from another test. */
    @BeforeEach
    @AfterEach
    void drain() {
        for (int i = 0; i < 20; i++) TickBacklog.ticksToBegin(0, true, true);
    }

    @Test
    void spreadsFiveTicksOverFrames() {
        int[] begun = new int[8];
        for (int i = 0; i < 8; i++) begun[i] = TickBacklog.ticksToBegin(i == 0 ? 5 : 0, true, true);
        int most = 0, sum = 0;
        for (int n : begun) {
            most = Math.max(most, n);
            sum += n;
        }
        if (sum != 5 || most > 2 || begun[7] != 0) fail(Arrays.toString(begun));
    }

    @Test
    void losesAndAddsNoneWithAnyFrames() {
        var random = new Random(7);
        long asked = 0, done = 0;
        for (int frame = 0; frame < 100_000; frame++) {
            // Never so many that the original would leave some out as well.
            int due = random.nextInt(10) == 0 ? random.nextInt(4) : 0;
            asked += due;
            int now = TickBacklog.ticksToBegin(due, true, true);
            done += now;
            if (now < 0 || done > asked || asked - done > 10) fail("asked " + asked + " done " + done);
        }
        for (int i = 0; i < 10; i++) done += TickBacklog.ticksToBegin(0, true, true);
        if (done != asked) fail("asked " + asked + " done " + done);
    }

    @Test
    void keepsUpWithFramesThatAreAlwaysLong() {
        long asked = 0, done = 0;
        for (int frame = 0; frame < 100; frame++) {
            asked += 5;
            done += TickBacklog.ticksToBegin(5, true, true);
        }
        for (int i = 0; i < 10; i++) done += TickBacklog.ticksToBegin(0, true, true);
        if (done != asked) fail("asked " + asked + " done " + done);
    }

    @Test
    void aLongLoadDoesNotForceSevenTicksIntoTheFirstFastFrame() {
        assertEquals(1, TickBacklog.catchUp(10, 0));
        assertEquals(2, TickBacklog.catchUp(10, 1));
        assertEquals(6, TickBacklog.catchUp(10, 5));
        assertEquals(1, TickBacklog.catchUp(4, 3));
    }

    @Test
    void waitsForThePlayersSurroundingsButNotForever() {
        long done = 0;
        for (int frame = 0; frame < 9; frame++) done += TickBacklog.ticksToBegin(1, true, false);
        if (done != 0 || TickBacklog.ticksToBegin(1, true, false) != 1) fail("held " + done);
        for (int i = 0; i < 9; i++) done += TickBacklog.ticksToBegin(0, true, true);
        if (done != 9) fail("after a hold " + done);
    }

    @Test
    void onAServerEverythingOwedHappensAtOnce() {
        TickBacklog.ticksToBegin(4, true, true);
        if (TickBacklog.ticksToBegin(1, false, true) != 4 || TickBacklog.ticksToBegin(0, true, true) != 0)
            fail("owed ticks were lost");
    }
}
