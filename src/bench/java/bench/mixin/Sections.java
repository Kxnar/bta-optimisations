package bench.mixin;

import java.util.Map;
import java.util.TreeMap;
import net.minecraft.core.util.debug.Debug;
import net.minecraft.core.util.debug.Debug.Profiler;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Sums of BTA's own frame profiler. */
@Mixin(value = Debug.class, remap = false)
abstract class Sections {
    @Shadow
    @Final
    public static Profiler baseProfiler;

    @Unique
    private static final boolean bench$on = Boolean.getBoolean("bench.sections");

    @Unique
    private static final TreeMap<String, Long> bench$sums = new TreeMap<>();

    @Unique
    private static int bench$frames;

    @Unique
    private static long bench$since;

    @Unique
    private static void bench$add(Profiler p, String path) {
        if (p.time != 0) bench$sums.merge(path, p.time, Long::sum);
        for (var child : p.allProfilers) bench$add(child, path + "/" + child.name);
    }

    @Unique
    private static void bench$slow(Profiler p, String path, Map<String, Long> to) {
        for (var child : p.allProfilers)
            if (child.time > 5_000_000L) {
                to.put(path + child.name, child.time / 1000000);
                bench$slow(child, path + child.name + "/", to);
            }
    }

    @Inject(method = "reset()V", at = @At("HEAD"))
    private static void bench$frame(CallbackInfo ci) {
        if (!bench$on) return;
        bench$add(baseProfiler, "");
        if (baseProfiler.time > 30_000_000L) {
            var slow = new TreeMap<String, Long>();
            bench$slow(baseProfiler, "", slow);
            System.out.println("SLOW " + baseProfiler.time / 1000000 + " " + slow);
        }
        bench$frames++;
        long now = System.nanoTime();
        if (now - bench$since < 10_000_000_000L) return;
        bench$since = now;
        for (var entry : bench$sums.entrySet())
            if (entry.getValue() > 50_000 * bench$frames / 100)
                System.out.printf("SECTION %d %.1f %s%n", bench$frames, entry.getValue() / 1e7, entry.getKey());
        bench$sums.clear();
        bench$frames = 0;
    }
}
