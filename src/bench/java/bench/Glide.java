package bench;

import java.util.Arrays;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.option.GameSettings;

/**
 * Flies the way a player does: the forward key is held, and ticks move the player. The other
 * parts of the benchmark place the camera by the clock in every frame, so they cannot see it
 * stand still while the world is late, or move unevenly.
 *
 * What counts is what a screen shows. Each of its refreshes takes the newest finished frame, and
 * the camera should have moved by the same distance since the refresh before.
 */
final class Glide {
    private Glide() {}

    private static final double HZ = Double.parseDouble(System.getProperty("bench.hz", "120"));
    /** Turn the head from side to side meanwhile. */
    private static final boolean LOOK = Boolean.getBoolean("bench.look");

    private static long[] at = new long[1 << 18];
    private static double[] x = new double[1 << 18], z = new double[1 << 18];
    private static int n, ticks;

    private static boolean held;
    /** Starts the flight. True once it has reached its speed. */
    static boolean fly(Minecraft minecraft, long since) {
        if (!held) {
            held = true;
            minecraft.thePlayer.setNoclip(true);
            minecraft.thePlayer.yd = 0;
            minecraft.thePlayer.input.keyEvent(GameSettings.KEY_FORWARD.getKeyCode(), -1, true);
        }
        n = 0;
        ticks = minecraft.ticksRan;
        return since > 2_500_000_000L;
    }

    static void stop(Minecraft minecraft) {
        held = false;
        minecraft.thePlayer.input.keyEvent(GameSettings.KEY_FORWARD.getKeyCode(), -1, false);
    }

    /** After the ticks of a frame, before it is drawn. The frame before is about to be shown. */
    static void frame(Minecraft minecraft, long now, double t) {
        if (LOOK) minecraft.thePlayer.yRotO = minecraft.thePlayer.yRot = (float) (270 + 20 * Math.sin(t));
        if (n == at.length) {
            at = Arrays.copyOf(at, 2 * n);
            x = Arrays.copyOf(x, 2 * n);
            z = Arrays.copyOf(z, 2 * n);
        }
        var eye = minecraft.activeCamera;
        at[n] = now;
        x[n] = eye.getX(minecraft.timer.partialTicks);
        z[n++] = eye.getZ(minecraft.timer.partialTicks);
    }

    private static final boolean VSYNC = Boolean.getBoolean("bench.vsync");
    private static double ux, uz;

    private static double way(int k) {
        return (x[k] - x[0]) * ux + (z[k] - z[0]) * uz;
    }

    /** Where each refresh shows the camera if it takes the newest frame. Frame k is finished when frame k+1 begins. */
    private static double[] newest() {
        var shown = new double[(int) ((at[n - 1] - at[1]) * HZ / 1e9) + 1];
        for (int j = 0, k = 0; j < shown.length; j++) {
            long now = at[1] + (long) (j * 1e9 / HZ);
            while (k + 2 < n && at[k + 2] <= now) k++;
            shown[j] = way(k);
        }
        return shown;
    }

    /** The same with vsync, where each refresh shows the next frame. One frame is waiting, so only a longer delay is seen. */
    private static double[] waiting() {
        var shown = new double[2 * n];
        int m = 0;
        double behind = 0;
        for (int k = 1; k + 1 < n; k++) {
            behind = Math.max(0, behind + (at[k + 1] - at[k]) * HZ / 1e9 - 1);
            for (; behind > 1 && m < shown.length - 1; behind--) {
                shown[m] = m == 0 ? way(k) : shown[m - 1];
                m++;
            }
            if (m < shown.length) shown[m++] = way(k);
        }
        return Arrays.copyOf(shown, m);
    }

    static void report() {
        var minecraft = Minecraft.getMinecraft();
        double seconds = (at[n - 1] - at[0]) / 1e9;
        // Distance along the way, so that a step back counts as one.
        double length = Math.hypot(x[n - 1] - x[0], z[n - 1] - z[0]);
        ux = (x[n - 1] - x[0]) / length;
        uz = (z[n - 1] - z[0]) / length;
        double speed = length / seconds, ideal = speed / HZ;
        int refreshes = 0, still = 0, back = 0;
        double sum = 0, most = 0, run = 0, longest = 0;
        double[] shown = VSYNC ? waiting() : newest(), off = new double[shown.length];
        for (int j = 1; j < shown.length; j++) {
            double step = (shown[j] - shown[j - 1]) / ideal;
            off[refreshes++] = Math.abs(step - 1);
            sum += (step - 1) * (step - 1);
            most = Math.max(most, step);
            if (step < -0.02) back++;
            if (step < 0.2) {
                still++;
                run += 1000 / HZ;
                longest = Math.max(longest, run);
            } else run = 0;
        }
        Arrays.sort(off, 0, refreshes);
        // How far each frame is from where an even flight would be, as time.
        double[] late = new double[n];
        for (int i = 0; i < n; i++) late[i] = ((x[i] - x[0]) * ux + (z[i] - z[0]) * uz) / speed - (at[i] - at[0]) / 1e9;
        double worst = 0;
        for (int i = 1; i < n; i++) worst = Math.max(worst, Math.abs(late[i] - late[i - 1]));
        System.out.printf(
                Locale.ROOT,
                "BENCH motion hz=%.0f speed=%.1f judder=%.1f%% off95=%.1f%% off99=%.1f%% still=%.2f%% stuck=%.0fms"
                        + " leap=%.1fx back=%d slip=%.1fms ticks=%.1f/s%n",
                HZ,
                speed,
                100 * Math.sqrt(sum / refreshes),
                100 * off[(int) (refreshes * .95)],
                100 * off[(int) (refreshes * .99)],
                100. * still / refreshes,
                longest,
                most,
                back,
                worst * 1000,
                (minecraft.ticksRan - ticks) / seconds);
    }
}
