package dev.kxnar.bta;

import dev.kxnar.bta.pacing.RefreshBeat;
import dev.kxnar.bta.pacing.TickBacklog;
import java.util.Arrays;
import java.util.Random;

/** Ticks that a long frame has missed: all of them happen, but not all at once. */
final class PaceTests {
    static void run() {
        // Five at once.
        int[] begun = new int[8];
        for (int i = 0; i < 8; i++) begun[i] = TickBacklog.ticksToBegin(i == 0 ? 5 : 0, true, true);
        int most = 0, sum = 0;
        for (int n : begun) {
            most = Math.max(most, n);
            sum += n;
        }
        if (sum != 5 || most > 2 || begun[7] != 0) throw new AssertionError(Arrays.toString(begun));

        // Whatever the frames are like, no tick is lost or added, and none begins before its time.
        var random = new Random(7);
        long asked = 0, done = 0;
        for (int frame = 0; frame < 100_000; frame++) {
            // Never so many that the original would leave some out as well.
            int due = random.nextInt(10) == 0 ? random.nextInt(4) : 0;
            asked += due;
            int now = TickBacklog.ticksToBegin(due, true, true);
            done += now;
            if (now < 0 || done > asked || asked - done > 10)
                throw new AssertionError("asked " + asked + " done " + done);
        }
        for (int i = 0; i < 10; i++) done += TickBacklog.ticksToBegin(0, true, true);
        if (done != asked) throw new AssertionError("asked " + asked + " done " + done);

        // Frames that are always this long have to do that many, and nothing is lost.
        asked = done = 0;
        for (int frame = 0; frame < 100; frame++) {
            asked += 5;
            done += TickBacklog.ticksToBegin(5, true, true);
        }
        for (int i = 0; i < 10; i++) done += TickBacklog.ticksToBegin(0, true, true);
        if (done != asked) throw new AssertionError("asked " + asked + " done " + done);

        // They wait for the player's surroundings, but not for so long that the clock would drop any.
        asked = done = 0;
        for (int frame = 0; frame < 9; frame++) done += TickBacklog.ticksToBegin(1, true, false);
        if (done != 0 || TickBacklog.ticksToBegin(1, true, false) != 1) throw new AssertionError("held " + done);
        for (int i = 0; i < 9; i++) done += TickBacklog.ticksToBegin(0, true, true);
        if (done != 9) throw new AssertionError("after a hold " + done);

        // On a server the original decides, and gets what was still owed.
        TickBacklog.ticksToBegin(4, true, true);
        if (TickBacklog.ticksToBegin(1, false, true) != 4 || TickBacklog.ticksToBegin(0, true, true) != 0)
            throw new AssertionError("owed ticks were lost");
        System.out.println("Pacing of ticks after long frames passed");
        beat();
    }

    /** Frames that begin unevenly still show even steps with vsync, and nothing else is touched. */
    private static void beat() {
        var random = new Random(3);
        for (double hz : new double[] {48, 60, 120, 165}) {
            var beat = new RefreshBeat();
            double period = 1e9 / hz;
            long last = 0;
            double worst = 0, rough = 0;
            long before = 0;
            for (int i = 1; i < 4000; i++) {
                // A refresh is missed now and then, and two frames in a row start late and early.
                if (i % 700 == 0) last += (long) period;
                long now = 1_000_000_000L + last + (long) (i * period + random.nextGaussian() * period * .06);
                long shown = beat.time(now);
                if (Math.abs(shown - now) > period || shown < before)
                    throw new AssertionError(hz + " Hz: " + (shown - now) + " ns off");
                if (i > 200 && i % 700 > 40) worst = Math.max(worst, Math.abs(shown - before - period) / period);
                if (i > 200 && i % 700 > 40) rough += Math.abs(shown - before - period) / period;
                before = shown;
            }
            if (worst > .06 || rough / 3400 > .02)
                throw new AssertionError(hz + " Hz: steps are " + worst + " and " + rough / 3400 + " uneven");
        }
        // Without a rhythm the clock is right.
        var beat = new RefreshBeat();
        long now = 0, before = 0;
        for (int i = 0; i < 2000; i++) {
            now += 1_000_000 + random.nextInt(20_000_000);
            long shown = beat.time(now);
            if (i > 100 && shown != now || shown < before)
                throw new AssertionError("a beat where there is none: " + (shown - now));
            before = shown;
        }
        // A pause does not leave it behind.
        if (beat.time(now += 5_000_000_000L) != now) throw new AssertionError("late after a pause");
        System.out.println("Even steps with vsync passed");
    }
}
