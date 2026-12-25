package fixture;

import java.util.Arrays;
import net.minecraft.client.Minecraft;

/** Fixed number of swap intervals. Include every interval, including ticks and
 * any newly dirty sections. Never pause the clock or service work out of band. */
final class RenderRoute {
    static final boolean ENABLED = Boolean.getBoolean("fixture.renderRoute");
    private static final int TURN = 1024;
    static final int N = TURN * Integer.getInteger("fixture.routeCycles", 1);
    private static int first, ticks;
    private static double height;
    private static int recentres;

    static void window(int phase) {
        if (!Boolean.getBoolean("btaopt.vkProfile")) return;
        try {
            Class.forName("dev.kxnar.bta.vulkan.FrameStats")
                    .getMethod("window", int.class)
                    .invoke(null, phase);
        } catch (ClassNotFoundException old) {
            /* Earlier build. */
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static boolean finished;

    static boolean measuring() {
        return first != 0 && !finished;
    }

    static void anchor(int y) {
        height = y;
    }

    static boolean advance(Minecraft minecraft, int frame, int quiet, long[] times) {
        if (frame % 2048 == 1)
            System.out.println("ROUTE position=" + minecraft.thePlayer.x + "," + minecraft.thePlayer.y + ","
                    + minecraft.thePlayer.z + " recentres=" + recentres + " alive=" + minecraft.thePlayer.isAlive());
        if (!minecraft.thePlayer.isAlive()) throw new AssertionError("route player died");
        // Pin the fixture to its requested column if a mob displaces the idle
        // player. Retain all entity ticks and report every correction.
        if ((first == 0 || frame - first < N || frame - first > 2 * N)
                && (minecraft.thePlayer.x < 2
                        || minecraft.thePlayer.x >= 14
                        || minecraft.thePlayer.z < 2
                        || minecraft.thePlayer.z >= 14)) {
            minecraft.thePlayer.moveTo(8.5, height, 8.5, 0, 20);
            minecraft.renderGlobal.resortChunks(8, (int) height, 8);
            recentres++;
        }
        if (first == 0) {
            if (quiet < 180) return false;
            DenseScene.check(minecraft);
            first = frame;
            window(1);
            ticks = minecraft.ticksRan;
            height = minecraft.thePlayer.y;
            if (TerrainTimers.ENABLED) TerrainTimers.start();
        }
        int i = frame - first;
        if (i == N || i == 2 * N) {
            window(i == N ? 2 : 0);
            long[] dt = new long[N];
            int start = frame - N - 1;
            for (int j = 0; j < N; j++) dt[j] = times[start + j + 1] - times[start + j];
            Arrays.sort(dt);
            System.out.println(
                    "RENDER_ROUTE " + (i == N ? "stationary" : "moving") + " n=" + N + " start=" + (start + 1)
                            + " ticks=" + (minecraft.ticksRan - ticks) + " ns=" + (times[frame - 1] - times[start])
                            + " p50=" + dt[N / 2] + " p95=" + dt[(95 * N + 99) / 100 - 1] + " p99="
                            + dt[(99 * N + 99) / 100 - 1] + " worst=" + dt[N - 1]);
            ticks = minecraft.ticksRan;
        }
        if (i >= N && i < 2 * N) {
            // Repeat exactly the same positions and angles, including the
            // starting pose. Keep the rotation speed unchanged.
            int j = (i - N) % TURN;
            double angle = j * 2 * Math.PI / TURN;
            minecraft.thePlayer.moveTo(
                    8.5 + 5 * Math.sin(angle), height, 8.5 + 5 * Math.cos(angle), 360f * j / TURN, 20);
        }
        if (i == 2 * N) {
            if (TerrainTimers.ENABLED) TerrainTimers.finish();
            // Require the ordinary 180 clean intervals, including a final
            // coverage record. Never write a drain message on every timed swap.
            finished = true;
        }
        return i <= 2 * N;
    }
}
