package dev.kxnar.bta.startup;

import dev.kxnar.bta.texture.AtlasPixelCache;
import dev.kxnar.bta.texture.ColormapCache;
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Overlaps strictly private, read-only local disk cache preloads (atlas-v1.bin and
 * colormap bundle menu-30.bin) with GLFW/OpenGL startup. Touches zero BTA classes,
 * zero static registries, zero callbacks and zero native libraries off-thread.
 */
public final class StartupCacheLoader {
    private static ExecutorService pool;
    private static Future<AtlasPixelCache> atlasFuture;
    private static Future<?> colorBundleFuture;

    private StartupCacheLoader() {}

    public static void begin(Path gameDir) {
        if (gameDir == null || Runtime.getRuntime().availableProcessors() < 2) return;
        pool = Executors.newSingleThreadExecutor(r -> {
            var thread = new Thread(null, r, "BTA cache preload", 0L, false);
            thread.setDaemon(true);
            return thread;
        });
        if (AtlasPixelCache.supported()) {
            atlasFuture = pool.submit(() -> new AtlasPixelCache(gameDir));
        }
        colorBundleFuture = pool.submit(() -> ColormapCache.preloadBundle(gameDir));
    }

    public static AtlasPixelCache takeAtlas() {
        Future<AtlasPixelCache> future = atlasFuture;
        atlasFuture = null;
        if (future == null) return null;
        try {
            return future.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException ignored) {
            return null;
        }
    }

    public static void awaitColorBundle() {
        Future<?> future = colorBundleFuture;
        colorBundleFuture = null;
        if (future == null) return;
        boolean interrupted = false;
        while (true) {
            try {
                future.get();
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
