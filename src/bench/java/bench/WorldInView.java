package bench;

import static bench.Bench.game;

import bench.mixin.CompiledFlag;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import net.minecraft.client.render.terrain.ChunkRenderer;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.provider.ChunkProviderThreaded;

/** How much of the world in range has been loaded and drawn. */
final class WorldInView {
    private WorldInView() {}

    private static Field loadedChunks, chunkRenderers, dirtyChunks;

    /** All that can be in range. */
    static int sections() {
        int width = 2 * Options.RENDER_DISTANCE + 1;
        return width * width * 16;
    }

    private static ChunkRenderer[] renderers() throws ReflectiveOperationException {
        if (chunkRenderers == null) chunkRenderers = field(game.renderGlobal.getClass(), "chunkRenderers");
        return (ChunkRenderer[]) chunkRenderers.get(game.renderGlobal);
    }

    private static boolean isMissing(ChunkRenderer section) {
        return !((CompiledFlag) section).bench$isCompiled();
    }

    /** Sections in range that have not been drawn where they are now. */
    static int missing() throws ReflectiveOperationException {
        int missing = 0;
        for (var section : renderers()) if (isMissing(section)) missing++;
        return missing;
    }

    /** Sections that have changed since they were drawn. */
    static int outdated() throws ReflectiveOperationException {
        if (dirtyChunks == null) dirtyChunks = field(game.renderGlobal.getClass(), "dirtyChunks");
        return ((List<?>) dirtyChunks.get(game.renderGlobal)).size();
    }

    static int lightUpdates() {
        return game.currentWorld.getLightingEngine().pendingUpdates();
    }

    /** The loaded columns, or null if BTA uses one of its two simpler ways of loading them. */
    @SuppressWarnings("unchecked")
    static Map<?, Chunk> columns() throws ReflectiveOperationException {
        var provider = game.currentWorld.getChunkProvider();
        if (!(provider instanceof ChunkProviderThreaded)) return null;
        if (loadedChunks == null) loadedChunks = field(provider.getClass(), "loadedChunks");
        return (Map<?, Chunk>) loadedChunks.get(provider);
    }

    static boolean areColumnsAroundLoaded() {
        int columnX = (int) Math.floor(Camera.x) >> 4, columnZ = (int) Math.floor(Camera.z) >> 4;
        for (int dz = -5; dz <= 5; dz++)
            for (int dx = -5; dx <= 5; dx++)
                if (!game.currentWorld.isChunkLoaded(columnX + dx, columnZ + dz)) return false;
        return true;
    }

    /** A private field of this class or of one that it extends. */
    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        for (var owner = type; owner != null; owner = owner.getSuperclass())
            for (var field : owner.getDeclaredFields())
                if (field.getName().equals(name)) {
                    field.setAccessible(true);
                    return field;
                }
        throw new NoSuchFieldException(name);
    }

    /**
     * Counts the missing sections a few at a time. There are thousands at a high render distance, so counting all of
     * them in one frame would show in the measurement.
     */
    static final class SlowCount {
        private static final int PER_FRAME = 1024;

        private int next, missing;

        boolean isAtStart() {
            return next == 0;
        }

        /** Returns the number of missing sections, or -1 if there are more to count in the next frame. */
        int go() throws ReflectiveOperationException {
            var all = renderers();
            int end = Math.min(all.length, next + PER_FRAME);
            for (; next < end; next++) if (isMissing(all[next])) missing++;
            if (next < all.length) return -1;
            int result = missing;
            next = missing = 0;
            return result;
        }
    }
}
