package btaoptimisations.pacing;

import static org.junit.jupiter.api.Assertions.fail;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** The time that a frame shows, with vsync. */
class RefreshBeatTest {
    @Test
    void unevenFramesShowEvenSteps() {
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
                if (Math.abs(shown - now) > period || shown < before) fail(hz + " Hz: " + (shown - now) + " ns off");
                if (i > 200 && i % 700 > 40) worst = Math.max(worst, Math.abs(shown - before - period) / period);
                if (i > 200 && i % 700 > 40) rough += Math.abs(shown - before - period) / period;
                before = shown;
            }
            if (worst > .06 || rough / 3400 > .02)
                fail(hz + " Hz: steps are " + worst + " and " + rough / 3400 + " uneven");
        }
    }

    @Test
    void withoutARhythmTheClockIsRight() {
        var random = new Random(3);
        var beat = new RefreshBeat();
        long now = 0, before = 0;
        for (int i = 0; i < 2000; i++) {
            now += 1_000_000 + random.nextInt(20_000_000);
            long shown = beat.time(now);
            if (i > 100 && shown != now || shown < before) fail("a beat where there is none: " + (shown - now));
            before = shown;
        }
        // A pause does not leave it behind.
        if (beat.time(now += 5_000_000_000L) != now) fail("late after a pause");
    }
}
