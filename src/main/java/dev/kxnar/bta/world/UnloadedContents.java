package dev.kxnar.bta.world;

import com.mojang.nbt.tags.CompoundTag;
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
 * Takes the entities and block entities of unloaded columns out of the lists of the world. Only for the game thread.
 *
 * <p>BTA leaves that to its next tick. That is too late for us, because an unloaded column can come back with the same
 * objects before then, and they would be in the lists twice.
 */
final class UnloadedContents {
    /** Fills the gap in a list that must not get shorter now. BTA skips it, because it is below the world. */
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
    private final WorldHooks hooks;
    private final List<Chunk> columns = new ArrayList<>();
    private boolean isNobodyInList;

    UnloadedContents(World world) {
        this.world = world;
        hooks = WorldHooks.of(world);
    }

    void add(Chunk column) {
        columns.add(column);
    }

    /** Handles all columns that were added since the last call. Returns false if there were none. */
    boolean remove() {
        // The tick of a block entity can load a column and so lead to here, while BTA is still going through the list.
        boolean isTicking = hooks.btaopt$isTickingBlockEntities();
        if (isNobodyInList && !isTicking) {
            world.tileEntityList.removeIf(tile -> tile == NOBODY);
            isNobodyInList = false;
        }
        if (columns.isEmpty()) return false;
        Set<TileEntity> blockEntities = null;
        Set<Entity> entities = null;
        for (Chunk column : columns) {
            if (!column.tileEntityMap.isEmpty()) {
                if (blockEntities == null) blockEntities = new HashSet<>();
                blockEntities.addAll(column.tileEntityMap.values());
            }
            for (int i = 0; i < 16; i++) {
                var inSection = column.getSection(i).entities;
                if (inSection.isEmpty()) continue;
                // The player is still in the world, just not in this column.
                inSection.removeIf(entity -> entity instanceof Player);
                if (inSection.isEmpty()) continue;
                if (entities == null) entities = new HashSet<>();
                entities.addAll(inSection);
            }
        }
        if (blockEntities != null) {
            var removedBlocks = blockEntities;
            if (isTicking) {
                isNobodyInList = true;
                world.tileEntityList.replaceAll(tile -> removedBlocks.contains(tile) ? NOBODY : tile);
            } else {
                world.tileEntityList.removeAll(removedBlocks);
            }
        }
        if (entities != null) {
            world.entities.removeAll(entities);
            hooks.btaopt$unloadedEntities().removeAll(entities);
        }
        columns.clear();
        return true;
    }
}
