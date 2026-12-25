package btaoptimisations.worldgen;

import btaoptimisations.world.BlockCells;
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

    static {
        LETS_FALL[0] = true;
        int count = Math.min(BlockCells.ID_COUNT, Blocks.blocksList.length);
        for (int id = 1; id < count; id++) {
            Block<?> block = Blocks.blocksList[id];
            if (block == null) continue;
            IS_CARVED[id] = Blocks.hasTag(id, BlockTags.CAVES_CUT_THROUGH);
            IS_SURFACE[id] = Blocks.hasTag(id, BlockTags.CAVE_GEN_REPLACES_SURFACE);
            LETS_FALL[id] = Blocks.hasTag(id, BlockTags.PLACE_OVERWRITES);
            FALLS[id] = fallsAsUsual(block);
            REACTS_TO_LOADING[id] = !doesNothing(block, "onChunkLoad", World.class, TilePosc.class);
            REACTS_TO_PLACING[id] = !doesNothing(block, "onPlacedByWorld", World.class, TilePosc.class);
            IS_SWAPPABLE[id] = Blocks.lightBlock[id] != 0
                    && !block.isEntityTile
                    && doesNothing(block, "onRemoved", World.class, TilePosc.class, int.class);
        }
    }

    static boolean anyReactsToLoading(short[] blocks) {
        for (short cell : blocks) if (REACTS_TO_LOADING[cell & BlockCells.ID_MASK]) return true;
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
