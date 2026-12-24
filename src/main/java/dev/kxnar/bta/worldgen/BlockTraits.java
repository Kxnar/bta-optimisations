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

/** Block properties that worldgen asks for once per cell, by id. Built after registration is over. */
final class BlockTraits {
    private BlockTraits() {}

    /** Can be swapped for another such block by writing its id. Opaque to the height map and
     * without a tile entity or a removal callback. */
    static final boolean[] PLAIN = new boolean[BlockCells.ID_COUNT];
    /** Does something when placed, as gravel does. */
    static final boolean[] PLACED = new boolean[BlockCells.ID_COUNT];
    /** Plain falling block whose onPlacedByWorld only schedules an update. */
    static final boolean[] FALLS = new boolean[BlockCells.ID_COUNT];
    /** Air or PLACE_OVERWRITES: a falling block can fall into this cell. */
    static final boolean[] OVERWRITE = new boolean[BlockCells.ID_COUNT];

    static final boolean[] CARVED = new boolean[BlockCells.ID_COUNT];
    static final boolean[] SURFACE = new boolean[BlockCells.ID_COUNT];
    /** Has its own onChunkLoad. Everything else can skip the visit. */
    static final boolean[] REACTS = new boolean[BlockCells.ID_COUNT];

    static {
        OVERWRITE[0] = true;
        for (int id = 0; id < BlockCells.ID_COUNT && id < Blocks.blocksList.length; id++) {
            Block<?> block = Blocks.blocksList[id];
            if (block == null) continue;
            CARVED[id] = Blocks.hasTag(id, BlockTags.CAVES_CUT_THROUGH);
            SURFACE[id] = Blocks.hasTag(id, BlockTags.CAVE_GEN_REPLACES_SURFACE);
            OVERWRITE[id] = id == 0 || Blocks.hasTag(id, BlockTags.PLACE_OVERWRITES);
            FALLS[id] = block.getClass() == Block.class
                    && block.getLogic() instanceof BlockLogicFallingBlock
                    && inheritsFrom(
                            block.getLogic(),
                            BlockLogicFallingBlock.class,
                            "onPlacedByWorld",
                            World.class,
                            TilePosc.class)
                    && inheritsFrom(
                            block.getLogic(),
                            BlockLogicFallingBlock.class,
                            "updateTick",
                            World.class,
                            TilePosc.class,
                            Random.class,
                            boolean.class);
            REACTS[id] = !inherits(block, "onChunkLoad", World.class, TilePosc.class);
            PLACED[id] = !inherits(block, "onPlacedByWorld", World.class, TilePosc.class);
            PLAIN[id] = id != 0
                    && Blocks.lightBlock[id] != 0
                    && !block.isEntityTile
                    && inherits(block, "onRemoved", World.class, TilePosc.class, int.class);
        }
    }

    static boolean anyReacts(short[] blocks) {
        for (short cell : blocks) if (REACTS[cell & BlockCells.ID_MASK]) return true;
        return false;
    }

    private static boolean inheritsFrom(Object instance, Class<?> owner, String method, Class<?>... args) {
        try {
            return instance.getClass().getMethod(method, args).getDeclaringClass() == owner;
        } catch (ReflectiveOperationException unknown) {
            return false;
        }
    }

    private static boolean inherits(Block<?> block, String method, Class<?>... args) {
        try {
            return block.getClass().getMethod(method, args).getDeclaringClass() == Block.class
                    && block.getLogic().getClass().getMethod(method, args).getDeclaringClass() == BlockLogic.class;
        } catch (ReflectiveOperationException unknown) {
            return false;
        }
    }
}
