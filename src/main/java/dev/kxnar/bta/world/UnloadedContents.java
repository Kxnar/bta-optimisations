package dev.kxnar.bta.world;

import com.mojang.nbt.tags.CompoundTag;
import dev.kxnar.bta.worldgen.WorkerWorldHooks;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.entity.player.Player;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;

/**
 * Takes the entities and block entities of unloaded columns out of the lists of the world.
 *
 * <p>BTA does so in the next tick of the entities. Here a column stays in memory and can come back with the
 * same objects, so they have to be gone from the lists before that. A paused game does not even have a tick.
 */
final class UnloadedContents {
    /**
     * Takes the place of a block entity that is gone, while the list must not get shorter. It is outside of
     * the world, so BTA passes over it.
     */
    private static final TileEntity NOBODY = new TileEntity() {
        {
            tilePos.y = -1;
        }

        @Override
        public void readAdditionalData(CompoundTag tag) {}

        @Override
        public void writeAdditionalData(CompoundTag tag) {}
    };

    private final World world;
    private final WorkerWorldHooks hooks;
    /** Columns that were unloaded since the last call of {@link #remove}. */
    private final List<Chunk> columns = new ArrayList<>();

    private boolean nobodyInList;

    UnloadedContents(World world) {
        this.world = world;
        hooks = (WorkerWorldHooks) world;
    }

    void add(Chunk column) {
        columns.add(column);
    }

    /** Returns whether there were any columns. */
    boolean remove() {
        // A block entity can need a column in its tick, and that tick goes through the list by index.
        boolean ticking = hooks.btaopt$tickingBlockEntities();
        if (nobodyInList && !ticking) {
            world.tileEntityList.removeIf(tile -> tile == NOBODY);
            nobodyInList = false;
        }
        if (columns.isEmpty()) return false;
        // The lists are long, so go through them once for all columns.
        Set<TileEntity> blockEntities = new HashSet<>();
        Set<Entity> entities = new HashSet<>();
        for (Chunk column : columns) {
            blockEntities.addAll(column.tileEntityMap.values());
            for (int i = 0; i < 16; i++) {
                var inSection = column.getSection(i).entities;
                if (inSection.isEmpty()) continue;
                // BTA never takes the player off its list. They have only moved elsewhere.
                inSection.removeIf(entity -> entity instanceof Player);
                entities.addAll(inSection);
            }
        }
        if (!blockEntities.isEmpty()) {
            if (ticking) {
                nobodyInList = true;
                world.tileEntityList.replaceAll(tile -> blockEntities.contains(tile) ? NOBODY : tile);
            } else world.tileEntityList.removeAll(blockEntities);
        }
        if (!entities.isEmpty()) {
            world.entities.removeAll(entities);
            hooks.btaopt$unloadedEntities().removeAll(entities);
        }
        columns.clear();
        return true;
    }
}
