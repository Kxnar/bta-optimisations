package dev.kxnar.bta.pacing;

/**
 * Leaves the loading screen up while the first frames of a world are drawn. Java loads and compiles code the first time
 * it is needed, so these frames take many times as long as those that follow. The game draws them as usual, but the
 * window goes on showing the loading screen.
 */
public final class LoadingScreenHold {
    private LoadingScreenHold() {}

    /** The longest time to leave it up, even if frames are still long. */
    private static final long MOST_NANOS = Long.getLong("btaopt.veilMillis", 1500) * 1_000_000;
    /** It goes once no frame has taken longer than this for that long, which includes a few ticks. */
    private static final long SHORT_FRAME_NANOS = 16_000_000, CALM_NANOS = 250_000_000;

    private static boolean isHeld;
    /** When it began, when the last frame began, and when the last long frame ended. */
    private static long start, lastFrame, lastLongFrame;

    /** The game is done with loading a world. */
    public static void begin() {
        if (MOST_NANOS <= 0) return;
        isHeld = true;
        start = lastFrame = lastLongFrame = System.nanoTime();
    }

    /** Before each frame of a world. */
    public static void frame() {
        if (!isHeld) return;
        long now = System.nanoTime();
        if (now - lastFrame > SHORT_FRAME_NANOS) lastLongFrame = now;
        lastFrame = now;
        // The world also has to catch up with the ticks that it missed while it was loading.
        boolean isCalm = now - lastLongFrame > CALM_NANOS && !TickBacklog.worldBehindClock();
        if (isCalm || now - start > MOST_NANOS) end();
    }

    public static void end() {
        isHeld = false;
    }

    /** Whether to draw frames without showing them. */
    public static boolean isHeld() {
        return isHeld;
    }
}
