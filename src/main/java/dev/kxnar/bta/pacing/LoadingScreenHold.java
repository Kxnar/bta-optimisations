package dev.kxnar.bta.pacing;

/**
 * Leaves the loading screen up while the first frames of a world are drawn.
 *
 * Java loads and compiles the code for a frame the first time it is needed, so
 * the first ones take many times as long as those that follow. They are drawn in
 * full, as the game goes on as usual, but the window goes on showing what it did.
 */
public final class LoadingScreenHold {
    private LoadingScreenHold() {}

    /** Longest time to leave it up, in nanoseconds. */
    private static final long MOST = Long.getLong("btaopt.veilMillis", 1500) * 1_000_000;
    /** It goes once no frame has taken longer than this for that long. That includes a few ticks. */
    private static final long SHORT = 16_000_000, CALM = 250_000_000;

    private static boolean down;
    private static long since, last, calm;

    /** The game thread is done with loading a world. */
    public static void drop() {
        if (MOST <= 0) return;
        down = true;
        since = last = calm = System.nanoTime();
    }

    /** Before each frame of a world. */
    public static void frame() {
        if (!down) return;
        long now = System.nanoTime();
        if (now - last > SHORT) calm = now;
        last = now;
        // What the world missed while it was loading it catches up on before anybody looks.
        if (now - calm > CALM && !TickBacklog.worldBehindClock() || now - since > MOST) lift();
    }

    public static void lift() {
        down = false;
    }

    /** Whether to draw frames without showing them. */
    public static boolean down() {
        return down;
    }
}
