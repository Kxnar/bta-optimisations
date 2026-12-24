package bench;

import static bench.Bench.game;

/** The player stands in the air and turns around once. */
final class Standing extends Step {
    /** Width and height. Some are odd numbers, where rounding can go wrong. */
    private static final int[][] SIZES = {
        {1280, 720}, {801, 533}, {1600, 900}, {320, 240}, {1024, 1}, {1279, 719}, {640, 900}
    };

    private static final int RESIZES_PER_SECOND = 5;

    private int resizes;

    @Override
    boolean frame(long now, double seconds) {
        Camera.look(seconds * 360e9 / Options.STANDING, 20);
        if (Options.RESIZE && seconds * RESIZES_PER_SECOND > resizes) resize();
        if (now - times.start < Options.STANDING) return false;
        times.print("still", now);
        Pictures.take();
        return true;
    }

    private void resize() {
        int[] size = SIZES[resizes % SIZES.length];
        resizes++;
        if (resizes % 12 == 0) game.gameWindow.toggleFullscreen();
        else game.gameWindow.setWindowSize(size[0], size[1]);
    }
}
