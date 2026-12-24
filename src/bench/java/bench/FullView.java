package bench;

import java.util.Locale;

/** Waits until everything in range has been loaded, lit and drawn, and says how long it took. */
final class FullView {
    /** Counting takes long, so most frames go without. */
    private static final long BETWEEN_COUNTS = 50_000_000;

    private static final long BETWEEN_PROGRESS = 1_000_000_000;
    /** Light still changes far away for a while, which keeps a few sections outdated. */
    private static final int FEW_SECTIONS = 32;
    /** It has to stay complete for this many frames. */
    private static final int CALM_FRAMES = 60;

    private final String name;
    private final FrameTimes times;
    private final WorldInView.SlowCount count = new WorldInView.SlowCount();

    private long lastCount, nextProgress;
    private int calmFrames;
    /** Seconds until half and 90 % of it could be seen, all of it, and until nothing changed any more. */
    private double half, ninety, full, settled;

    FullView(String name, FrameTimes times) {
        this.name = name;
        this.times = times;
    }

    /** To be called in every frame until it returns true. */
    boolean isComplete(long now) throws Exception {
        if (calmFrames == 0 && count.isAtStart() && now - lastCount < BETWEEN_COUNTS) return false;
        int missing = calmFrames == 0 ? count.go() : WorldInView.missing();
        if (missing < 0) return false;
        lastCount = now;
        // The slow count is made of several frames, so it could have missed something.
        if (missing == 0) missing = WorldInView.missing();

        double seconds = times.seconds(now);
        int all = WorldInView.sections();
        // Right after a teleport the old sections still count as drawn, so these can go back.
        if (missing > all / 2) half = 0;
        else if (half == 0) half = seconds;
        if (missing > all / 10) ninety = 0;
        else if (ninety == 0) ninety = seconds;
        if (now >= nextProgress) {
            nextProgress = now + BETWEEN_PROGRESS;
            printProgress(seconds, missing);
        }

        boolean isDone = missing == 0 && WorldInView.lightUpdates() == 0 && WorldInView.outdated() < FEW_SECTIONS;
        if (!isDone) {
            calmFrames = 0;
            if (seconds * 1e9 <= Options.LIMIT) return false;
            System.out.println("BENCH " + name + " TIMEOUT missing=" + missing);
            return true;
        }
        if (calmFrames++ == 0) {
            settled = seconds;
            if (full == 0) {
                full = seconds;
                times.print(name + "-frames", now);
            }
        }
        if (calmFrames == 20) Pictures.take();
        if (calmFrames < CALM_FRAMES) return false;
        printResult();
        return true;
    }

    private void printProgress(double seconds, int missing) throws Exception {
        System.out.printf(
                Locale.ROOT,
                "BENCH progress %s t=%.1f loaded=%d missing=%d dirty=%d light=%d%n",
                name,
                seconds,
                loadedColumns(),
                missing,
                WorldInView.outdated(),
                WorldInView.lightUpdates());
    }

    private void printResult() throws Exception {
        System.out.printf(
                Locale.ROOT,
                "BENCH %s half=%.3f p90=%.3f full=%.3f settled=%.3f columns=%d sections=%d%n",
                name,
                half,
                ninety,
                full,
                settled,
                loadedColumns(),
                WorldInView.sections());
    }

    private static int loadedColumns() throws Exception {
        var columns = WorldInView.columns();
        return columns == null ? -1 : columns.size();
    }
}
