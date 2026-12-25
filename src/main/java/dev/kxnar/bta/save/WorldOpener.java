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

/** The session lock has been acquired. Both readers return owned NBT, never
 * live level objects. Only the constructor that requested them may consume
 * these two results, and every exit joins the reads before changing worlds. */
public final class WorldOpener {
    private static final ThreadLocal<WorldOpener> ACTIVE = new ThreadLocal<>();
    private static final ThreadPoolExecutor READERS =
            new ThreadPoolExecutor(2, 2, 3, TimeUnit.SECONDS, new ArrayBlockingQueue<>(2), task -> {
                var t = new Thread(null, task, "BTA session metadata", 0, false);
                t.setDaemon(true);
                return t;
            });

    static {
        READERS.allowCoreThreadTimeOut(true);
    }

    private final LevelStorage store;
    private final Dimension dimension;
    private final CompletableFuture<CompoundTag> level, region;
    private boolean readLevel, readDimension;

    private WorldOpener(LevelStorage store, Dimension dimension) {
        this.store = store;
        this.dimension = dimension;
        level = CompletableFuture.supplyAsync(store::getLevelDataRaw, READERS);
        try {
            region = CompletableFuture.supplyAsync(() -> store.getDimensionDataRaw(dimension), READERS);
        } catch (RuntimeException failure) {
            level.join();
            throw failure;
        }
    }

    public static WorldClient open(
            Minecraft client, LevelStorage store, WorldConfiguration config, Dimension dimension) {
        if (config != null || store.getClass() != LevelStorageClientSP.class || ACTIVE.get() != null)
            return new WorldClient(client, store, config, dimension);
        WorldCloser.await();
        store.checkSessionLock();
        WorldOpener scope;
        try {
            scope = new WorldOpener(store, dimension);
        } catch (RejectedExecutionException busy) {
            return new WorldClient(client, store, config, dimension);
        }
        ACTIVE.set(scope);
        try {
            return new WorldClient(client, store, config, dimension);
        } finally {
            ACTIVE.remove();
            CompletableFuture.allOf(scope.level, scope.region).join();
            System.out.println("WORLD_ENTRY level=" + scope.readLevel + " dimension=" + scope.readDimension);
        }
    }

    public static WorldOpener current(Object store) {
        var scope = ACTIVE.get();
        return scope != null && scope.store == store ? scope : null;
    }

    public boolean needsLevel() {
        return !readLevel;
    }

    public boolean needsDimension(Dimension key) {
        return !readDimension && key == dimension;
    }

    public LevelData level() {
        readLevel = true;
        var tag = level.join();
        return tag == null ? null : LevelData.deserialize(tag);
    }

    public DimensionData dimension() {
        readDimension = true;
        var tag = region.join();
        return tag == null ? null : DimensionData.fromCompoundTag(tag, dimension);
    }
}
