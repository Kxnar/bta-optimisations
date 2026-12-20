package dev.kxnar.bta;

import java.util.*;
import java.util.concurrent.*;
import net.minecraft.core.world.noise.*;

final class ForecastTests {
    private static NoiseWindow.Input input(Noise3D a, Noise3D b, int x, int z, double scale) {
        return new NoiseWindow.Input(a, b, x*4, 0, z*4, 5, 17, 5, scale, scale, scale);
    }

    static void run() throws Exception {
        Noise3D a = new FractalNoise3D<>(ImprovedPerlinNoise.genOctaves(-1L, 16, 0));
        Noise3D b = new FractalNoise3D<>(ImprovedPerlinNoise.genOctaves(-1L, 16, 16));
        var now = input(a,b,0,0,684.412);
        var next = input(a,b,-11,87,684.412);
        var window = new NoiseWindow(Runnable::run);
        if (window.take(now) != null) throw new AssertionError();
        window.prime(-11,87);
        var actual = window.take(next);
        for (int i = 0; i < 2; i++) {
            var expected = (i == 0 ? a : b).getRegion(null,-44,0,348,5,17,5,684.412,684.412,684.412);
            assert Arrays.equals(actual[i], expected);
        }
        for (var stale : List.of(now,input(a,b,-11,87,1.0),input(b,a,-11,87,684.412),
                new NoiseWindow.Input(a,b,-44,0,348,5,33,5,684.412,684.412,684.412))) {
            window.take(now);
            window.prime(-11,87);
            assert window.take(stale) == null;
        }
        var busy = new NoiseWindow(job -> { throw new RejectedExecutionException(); });
        busy.take(now);
        busy.prime(-11,87);
        assert busy.take(next) == null;
        var tasks = new ArrayList<Runnable>();
        var bounded = new NoiseWindow(tasks::add);
        bounded.take(now);
        bounded.prime(-11,87);
        bounded.prime(-11,87);
        assert tasks.size() == 1;
        var done = CompletableFuture.runAsync(bounded::close);
        long until = System.nanoTime() + 5_000_000_000L;
        while (!bounded.closed() && System.nanoTime() < until) Thread.onSpinWait();
        assert bounded.closed() && !done.isDone();
        tasks.get(0).run();
        done.get(5, TimeUnit.SECONDS);
        assert bounded.take(next) == null;
        bounded.prime(-11,87);
        assert tasks.size() == 1;
        System.out.println("Exact forecast, stale keys, saturation and close barrier passed");
    }
}
