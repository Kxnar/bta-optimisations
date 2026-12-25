package btaoptimisations.pacing;

/**
 * Keeps showing the loading screen while the first frames of a world are drawn. Java loads and compiles code when it is
 * first needed, so these frames take many times as long as later ones. The game draws them as usual, but does not show them.
 */
public final class LoadingScreenHold {
    private LoadingScreenHold() {}

    /** After this time it ends even if frames are still slow. */
    private static final long MAX_NANOS = Long.getLong("btaopt.veilMillis", 1500) * 1_000_000;

    private static final long SLOW_FRAME_NANOS = 16_000_000;
    /** It ends once there has been no slow frame for this long. That includes five ticks. */
    private static final long CALM_NANOS = 250_000_000;

    private static boolean isHeld;
    /** When it began, when the last frame began, and when the last slow frame ended. */
    private static long start, lastFrame, lastSlowFrame;

    /** To be called when a world has been loaded. */
    public static void begin() {
        if (MAX_NANOS <= 0) return;
        isHeld = true;
        start = lastFrame = lastSlowFrame = System.nanoTime();
    }

    /** To be called before each frame of a world. */
    public static void frame() {
        if (!isHeld) return;
        long now = System.nanoTime();
        if (now - lastFrame > SLOW_FRAME_NANOS) lastSlowFrame = now;
        lastFrame = now;
        // The world also has to catch up with the ticks that it missed while it was loading.
        boolean isCalm = now - lastSlowFrame > CALM_NANOS && !TickBacklog.worldBehindClock();
        if (isCalm || now - start > MAX_NANOS) end();
    }

    public static void end() {
        isHeld = false;
    }

    public static boolean isHeld() {
        return isHeld;
    }
}
