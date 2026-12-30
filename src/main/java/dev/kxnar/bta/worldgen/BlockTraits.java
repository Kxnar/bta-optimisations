package dev.kxnar.bta.worldgen;

import dev.kxnar.bta.world.BlockCells;
import java.util.Random;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.BlockLogic;
import net.minecraft.core.block.BlockLogicFallingBlock;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.tag.BlockTags;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.TilePosc;

/**
 * What world generation needs to know about each block, as tables by block id. Asking the block itself takes several
 * calls and lookups, and generation asks for most of the cells of a column. Made after all blocks are registered.
 */
final class BlockTraits {
    private BlockTraits() {}

    /**
     * Can be exchanged for another such block by just writing its id: the height map stays the same, there is no tile
     * entity, and the block does nothing when it is removed.
     */
    static final boolean[] IS_SWAPPABLE = new boolean[BlockCells.ID_COUNT];
    /** Does something when it is placed, as gravel does. */
    static final boolean[] REACTS_TO_PLACING = new boolean[BlockCells.ID_COUNT];
    /** Has its own onChunkLoad. */
    static final boolean[] REACTS_TO_LOADING = new boolean[BlockCells.ID_COUNT];

    /** Falls exactly as BTA's falling blocks do. */
    static final boolean[] FALLS = new boolean[BlockCells.ID_COUNT];
    /** A falling block can take its place, as it can with air. */
    static final boolean[] LETS_FALL = new boolean[BlockCells.ID_COUNT];

    /** Caves cut through it. */
    static final boolean[] IS_CARVED = new boolean[BlockCells.ID_COUNT];
    /** Where a cave removes it, the ground below becomes the new surface. */
    static final boolean[] IS_SURFACE = new boolean[BlockCells.ID_COUNT];

    private static final int REACTS_LOAD_COUNT, REACTS_LOAD_ID0, REACTS_LOAD_ID1, REACTS_LOAD_MIN, REACTS_LOAD_SPAN;

    static {
        LETS_FALL[0] = true;
        int count = Math.min(BlockCells.ID_COUNT, Blocks.blocksList.length);
        int reactsCount = 0, id0 = -1, id1 = -1, minId = Integer.MAX_VALUE, maxId = -1;
        for (int id = 1; id < count; id++) {
            Block<?> block = Blocks.blocksList[id];
            if (block == null) continue;
            IS_CARVED[id] = Blocks.hasTag(id, BlockTags.CAVES_CUT_THROUGH);
            IS_SURFACE[id] = Blocks.hasTag(id, BlockTags.CAVE_GEN_REPLACES_SURFACE);
            LETS_FALL[id] = Blocks.hasTag(id, BlockTags.PLACE_OVERWRITES);
            FALLS[id] = fallsAsUsual(block);
            boolean reactsLoad = !doesNothing(block, "onChunkLoad", World.class, TilePosc.class);
            REACTS_TO_LOADING[id] = reactsLoad;
            if (reactsLoad) {
                if (reactsCount == 0) id0 = id;
                else if (reactsCount == 1) id1 = id;
                reactsCount++;
                if (id < minId) minId = id;
                if (id > maxId) maxId = id;
            }
            REACTS_TO_PLACING[id] = !doesNothing(block, "onPlacedByWorld", World.class, TilePosc.class);
            IS_SWAPPABLE[id] = Blocks.lightBlock[id] != 0
                    && !block.isEntityTile
                    && doesNothing(block, "onRemoved", World.class, TilePosc.class, int.class);
        }
        REACTS_LOAD_COUNT = reactsCount;
        REACTS_LOAD_ID0 = id0;
        REACTS_LOAD_ID1 = id1;
        REACTS_LOAD_MIN = minId;
        REACTS_LOAD_SPAN = maxId >= minId ? maxId - minId : -1;
    }

    static boolean anyReactsToLoading(short[] blocks) {
        int count = REACTS_LOAD_COUNT;
        if (count == 0) return false;
        if (count == 1) {
            int target = REACTS_LOAD_ID0;
            for (short cell : blocks) if ((cell & BlockCells.ID_MASK) == target) return true;
            return false;
        }
        if (count == 2) {
            int a = REACTS_LOAD_ID0, b = REACTS_LOAD_ID1;
            for (short cell : blocks) {
                int id = cell & BlockCells.ID_MASK;
                if (id == a || id == b) return true;
            }
            return false;
        }
        int min = REACTS_LOAD_MIN, span = REACTS_LOAD_SPAN;
        boolean[] table = REACTS_TO_LOADING;
        for (short cell : blocks) {
            int id = cell & BlockCells.ID_MASK;
            if (Integer.compareUnsigned(id - min, span) <= 0 && table[id]) return true;
        }
        return false;
    }

    private static boolean fallsAsUsual(Block<?> block) {
        var falling = BlockLogicFallingBlock.class;
        return block.getClass() == Block.class
                && block.getLogic() instanceof BlockLogicFallingBlock logic
                && isDefinedBy(falling, logic, "onPlacedByWorld", World.class, TilePosc.class)
                && isDefinedBy(falling, logic, "updateTick", World.class, TilePosc.class, Random.class, boolean.class);
    }

    /** Whether neither the block nor its logic overrides this method, which does nothing by default. */
    private static boolean doesNothing(Block<?> block, String method, Class<?>... parameters) {
        return isDefinedBy(Block.class, block, method, parameters)
                && isDefinedBy(BlockLogic.class, block.getLogic(), method, parameters);
    }

    /** Whether calling this method runs the code of this class, and not that of a subclass. */
    private static boolean isDefinedBy(Class<?> owner, Object object, String method, Class<?>... parameters) {
        try {
            return object.getClass().getMethod(method, parameters).getDeclaringClass() == owner;
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }
}
