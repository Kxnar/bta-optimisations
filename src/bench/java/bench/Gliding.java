package bench;

import static bench.Bench.game;

import java.util.Arrays;
import java.util.Locale;
import net.minecraft.client.option.GameSettings;

/**
 * Flies the way a person does: the forward key is held, and ticks move the player. {@link Flying} places the camera by
 * the clock in every frame, so it cannot see the camera stand still while the world is late, or move unevenly.
 *
 * <p>What counts is what a screen shows. Each time it refreshes, the camera should have moved by the same distance as
 * the time before.
 */
final class Gliding extends Step {
    /** Presses the key and waits until the player flies at full speed. */
    static final class Start extends Step {
        @Override
        void begin() {
            Camera.lookFromAbove(270, 18);
            game.thePlayer.setNoclip(true);
            holdForward(true);
        }

        @Override
        boolean frame(long now, double seconds) {
            return seconds > 2.5;
        }
    }

    private static void holdForward(boolean isDown) {
        game.thePlayer.input.keyEvent(GameSettings.KEY_FORWARD.getKeyCode(), -1, isDown);
    }

    /** When each frame began, and where its camera was. */
    private long[] time = new long[1 << 18];

    private double[] x = new double[1 << 18], z = new double[1 << 18];
    private int frames;

    private int firstTick;
    private final WorldInView.SlowCount count = new WorldInView.SlowCount();

    @Override
    void begin() {
        firstTick = game.ticksRan;
    }

    @Override
    boolean frame(long now, double seconds) throws Exception {
        if (Options.TURN_HEAD) game.thePlayer.yRotO = game.thePlayer.yRot = (float) (270 + 20 * Math.sin(seconds));
        rememberCamera(now);
        int missing = count.go();
        if (missing >= 0) times.addHoles(missing / (double) WorldInView.sections());
        if (now - times.start < Options.GLIDING) return false;

        times.print("glide", now);
        printMotion();
        holdForward(false);
        Camera.x = game.thePlayer.x;
        Camera.y = game.thePlayer.y - 12;
        Camera.z = game.thePlayer.z;
        return true;
    }

    /** The ticks of this frame are done, and it is about to be drawn. */
    private void rememberCamera(long now) {
        if (frames == time.length) {
            time = Arrays.copyOf(time, 2 * frames);
            x = Arrays.copyOf(x, 2 * frames);
            z = Arrays.copyOf(z, 2 * frames);
        }
        time[frames] = now;
        x[frames] = game.activeCamera.getX(game.timer.partialTicks);
        z[frames] = game.activeCamera.getZ(game.timer.partialTicks);
        frames++;
    }

    /** How far each frame's camera is along the way. A step back makes this smaller. */
    private double[] distances() {
        double wayX = x[frames - 1] - x[0], wayZ = z[frames - 1] - z[0], length = Math.hypot(wayX, wayZ);
        var distances = new double[frames];
        for (int i = 0; i < frames; i++) distances[i] = ((x[i] - x[0]) * wayX + (z[i] - z[0]) * wayZ) / length;
        return distances;
    }

    /**
     * What each refresh of the screen shows if it takes the newest finished frame. A frame is finished when the next one
     * begins.
     */
    private double[] shownWithoutVsync(double[] distances) {
        double nanosPerRefresh = 1e9 / Options.REFRESH_RATE;
        var shown = new double[(int) ((time[frames - 1] - time[1]) / nanosPerRefresh) + 1];
        int frame = 0;
        for (int refresh = 0; refresh < shown.length; refresh++) {
            long now = time[1] + (long) (refresh * nanosPerRefresh);
            while (frame + 2 < frames && time[frame + 2] <= now) frame++;
            shown[refresh] = distances[frame];
        }
        return shown;
    }

    /**
     * The same with vsync, where each refresh shows the next frame. One frame is always waiting, so a late one only shows
     * if it is late by more than one refresh.
     */
    private double[] shownWithVsync(double[] distances) {
        var shown = new double[2 * frames];
        int refreshes = 0;
        double refreshesBehind = 0;
        for (int frame = 1; frame + 1 < frames; frame++) {
            double refreshesTaken = (time[frame + 1] - time[frame]) * Options.REFRESH_RATE / 1e9;
            refreshesBehind = Math.max(0, refreshesBehind + refreshesTaken - 1);
            for (; refreshesBehind > 1 && refreshes < shown.length - 1; refreshesBehind--) {
                shown[refreshes] = refreshes == 0 ? distances[frame] : shown[refreshes - 1];
                refreshes++;
            }
            if (refreshes < shown.length) shown[refreshes++] = distances[frame];
        }
        return Arrays.copyOf(shown, refreshes);
    }

    private void printMotion() {
        double[] distances = distances();
        double seconds = (time[frames - 1] - time[0]) / 1e9;
        double speed = distances[frames - 1] / seconds, evenStep = speed / Options.REFRESH_RATE;
        double[] shown = Options.VSYNC ? shownWithVsync(distances) : shownWithoutVsync(distances);

        int refreshes = shown.length - 1, still = 0, back = 0, stuck = 0, longestStuck = 0;
        double squares = 0, largest = 0;
        var errors = new double[refreshes];
        for (int i = 0; i < refreshes; i++) {
            // 1 if the camera moves as it should.
            double step = (shown[i + 1] - shown[i]) / evenStep;
            errors[i] = Math.abs(step - 1);
            squares += (step - 1) * (step - 1);
            largest = Math.max(largest, step);
            if (step < -0.02) back++;
            if (step < 0.2) {
                still++;
                stuck++;
                longestStuck = Math.max(longestStuck, stuck);
            } else stuck = 0;
        }
        Arrays.sort(errors);

        // How far the camera moved between two frames, compared to how much time passed.
        double slip = 0;
        for (int i = 1; i < frames; i++) {
            double moved = (distances[i] - distances[i - 1]) / speed, passed = (time[i] - time[i - 1]) / 1e9;
            slip = Math.max(slip, Math.abs(moved - passed));
        }
        System.out.printf(
                Locale.ROOT,
                "BENCH motion hz=%.0f speed=%.1f judder=%.1f%% off95=%.1f%% off99=%.1f%% still=%.2f%% stuck=%.0fms"
                        + " leap=%.1fx back=%d slip=%.1fms ticks=%.1f/s%n",
                Options.REFRESH_RATE,
                speed,
                100 * Math.sqrt(squares / refreshes),
                100 * errors[(int) (refreshes * 0.95)],
                100 * errors[(int) (refreshes * 0.99)],
                100. * still / refreshes,
                longestStuck * 1000 / Options.REFRESH_RATE,
                largest,
                back,
                slip * 1000,
                (game.ticksRan - firstTick) / seconds);
    }
}
