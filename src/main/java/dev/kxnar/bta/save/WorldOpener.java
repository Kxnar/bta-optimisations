package dev.kxnar.bta.save;

import com.mojang.nbt.tags.CompoundTag;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.world.WorldClient;
import net.minecraft.client.world.save.LevelStorageClientSP;
import net.minecraft.core.world.Dimension;
import net.minecraft.core.world.save.DimensionData;
import net.minecraft.core.world.save.LevelData;
import net.minecraft.core.world.save.LevelStorage;
import net.minecraft.core.world.settings.WorldConfiguration;

/**
 * Reads the files with the level and the dimension at the same time, while the constructor of the world does
 * other things. It then takes the results instead of reading the files itself ({@code WorldOpenMixin}).
 */
public final class WorldOpener {
    private static final ThreadPoolExecutor READERS =
            new ThreadPoolExecutor(2, 2, 3, TimeUnit.SECONDS, new ArrayBlockingQueue<>(2), task -> {
                var thread = new Thread(null, task, "BTA session metadata", 0, false);
                thread.setDaemon(true);
                return thread;
            });

    static {
        READERS.allowCoreThreadTimeOut(true);
    }

    /** What the world that this thread is constructing may take. */
    private static final ThreadLocal<WorldOpener> OPENING = new ThreadLocal<>();

    private final LevelStorage storage;
    private final Dimension dimension;
    private final CompletableFuture<CompoundTag> levelTag, dimensionTag;
    private boolean tookLevel, tookDimension;

    private WorldOpener(LevelStorage storage, Dimension dimension) {
        this.storage = storage;
        this.dimension = dimension;
        levelTag = CompletableFuture.supplyAsync(storage::getLevelDataRaw, READERS);
        try {
            dimensionTag = CompletableFuture.supplyAsync(() -> storage.getDimensionDataRaw(dimension), READERS);
        } catch (RuntimeException failure) {
            levelTag.join();
            throw failure;
        }
    }

    /** Instead of BTA's {@code new WorldClient(...)}. */
    public static WorldClient open(
            Minecraft client, LevelStorage storage, WorldConfiguration config, Dimension dimension) {
        // With a configuration, the world is a new one and has no files.
        if (config != null || storage.getClass() != LevelStorageClientSP.class || OPENING.get() != null)
            return new WorldClient(client, storage, config, dimension);
        WorldCloser.await();
        storage.checkSessionLock();
        WorldOpener opener;
        try {
            opener = new WorldOpener(storage, dimension);
        } catch (RejectedExecutionException busy) {
            return new WorldClient(client, storage, config, dimension);
        }
        OPENING.set(opener);
        try {
            return new WorldClient(client, storage, config, dimension);
        } finally {
            OPENING.remove();
            CompletableFuture.allOf(opener.levelTag, opener.dimensionTag).join();
        }
    }

    /** The one for this storage if its world is being constructed by this thread, or null. */
    public static WorldOpener current(Object storage) {
        var opener = OPENING.get();
        return opener != null && opener.storage == storage ? opener : null;
    }

    public boolean hasLevel() {
        return !tookLevel;
    }

    public boolean hasDimension(Dimension wanted) {
        return !tookDimension && wanted == dimension;
    }

    public LevelData takeLevel() {
        tookLevel = true;
        var tag = levelTag.join();
        return tag == null ? null : LevelData.deserialize(tag);
    }

    public DimensionData takeDimension() {
        tookDimension = true;
        var tag = dimensionTag.join();
        return tag == null ? null : DimensionData.fromCompoundTag(tag, dimension);
    }
}
