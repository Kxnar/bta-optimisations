package dev.kxnar.bta;

import java.nio.file.Path;
import java.util.concurrent.*;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Overlaps strictly private, read-only local disk cache preloads (atlas-v1.bin and
 * colormap bundle menu-30.bin) with GLFW/OpenGL startup. Touches zero BTA classes,
 * zero static registries, zero callbacks and zero native libraries off-thread.
 */
public final class StartupParallel {
    private static ExecutorService pool;
    private static Future<AtlasPixels> atlasFuture;
    private static Future<?> colorBundleFuture;

    private StartupParallel() {}

    public static void begin(Path gameDir) {
        if (gameDir == null || Runtime.getRuntime().availableProcessors() < 2) return;
        pool = Executors.newSingleThreadExecutor(r -> {
            var t = new Thread(null, r, "BTA cache preload", 0L, false);
            t.setDaemon(true);
            return t;
        });
        if (AtlasPixels.supported()) {
            atlasFuture = pool.submit(() -> new AtlasPixels(gameDir));
        }
        colorBundleFuture = pool.submit(() -> ColorCache.preloadBundle(gameDir));
    }

    public static AtlasPixels takeAtlas() {
        Future<AtlasPixels> f = atlasFuture;
        atlasFuture = null;
        if (f == null) return null;
        try {
            return f.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException ignored) {
            return null;
        }
    }

    public static void awaitColorBundle() {
        Future<?> f = colorBundleFuture;
        colorBundleFuture = null;
        if (f == null) return;
        boolean interrupted = false;
        while (true) {
            try {
                f.get();
                if (interrupted) Thread.currentThread().interrupt();
                return;
            } catch (InterruptedException ex) {
                interrupted = true;
            } catch (ExecutionException ignored) {
                if (interrupted) Thread.currentThread().interrupt();
                return;
            }
        }
    }

    public static void end() {
        ExecutorService exec = pool;
        pool = null;
        atlasFuture = null;
        colorBundleFuture = null;
        if (exec != null) exec.shutdown();
    }

    public static Path gameDirOrNull() {
        try {
            return FabricLoader.getInstance().getGameDir();
        } catch (Throwable ignored) {
            return null;
        }
    }
}
