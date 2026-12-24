package dev.kxnar.bta.mesh;

import dev.kxnar.bta.world.BlockCells;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.render.block.model.BlockModel;
import net.minecraft.client.render.block.model.BlockModelDispatcher;
import net.minecraft.client.render.block.model.BlockModelEmpty;
import net.minecraft.client.render.block.model.BlockModelFluid;
import net.minecraft.client.render.block.model.generic.BlockModelGeneric;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.BlockLogic;
import net.minecraft.core.block.BlockLogicFluidFlowing;
import net.minecraft.core.block.BlockLogicFluidStill;
import net.minecraft.core.block.BlockLogicGlowStone;
import net.minecraft.core.block.BlockLogicLeavesBase;
import net.minecraft.core.block.BlockLogicRubyglass;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.material.Material;
import net.minecraft.core.block.material.Materials;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.pos.TilePosc;
import org.useless.dragonfly.models.block.mojang.StaticBlockModelMojang;

/**
 * What the mesh builder needs to know about one kind of block. All of it stays the same until BTA loads its models
 * again, so it is worked out once for all blocks, and all threads use the same table.
 */
public final class BlockFacts {
    // ---- What a block does to the faces and the light next to it. One bit each, because SectionCells keeps them for
    // every cell.

    /** {@code Block.solid()}: light does not go around this corner. */
    static final int SOLID = 1;
    /** {@code Block.isSolidRender()}: hides the faces that touch it. */
    static final int OPAQUE = 2;
    /** Takes the brightest light around it for itself, as stairs and slabs do. */
    static final int LIT_BY_NEIGHBOURS = 4;
    /** Makes the corners next to it darker. Leaves do that only a little. */
    static final int DARKENS = 8, DARKENS_LIKE_LEAVES = 16;
    /** An ordinary block like stone. One cannot see past it. */
    static final int WALL = 32;
    /** From another mod, with rules of its own for any of the above. BTA has to draw the blocks next to it. */
    static final int UNKNOWN = 64;

    // ---- Kinds of fluid. Blocks with the same number above zero are the same fluid.

    /** Neither a fluid nor something that hides the side of one. */
    private static final int OPEN = 0;
    /** Hides the sides and the bottom of any fluid. */
    private static final int HIDES_FLUID = -1;

    // ---- The facts.

    /** For blocks without anything to draw. */
    static final int NO_PASS = -1;

    final BlockModel<?> model;
    /** 0 for solid blocks, 1 for translucent ones or {@link #NO_PASS}. */
    final int pass;

    final boolean isBlockEntity;
    /** Code from other mods may rely on running on the game thread. */
    final boolean needsGameThread;
    /** Whether nothing of it can be seen between six {@link #OPAQUE} blocks. */
    final boolean canBeBuried;

    final byte neighbourBits;
    private final int fluid;

    private BlockFacts(Block<?> block, List<Material> fluids) {
        model = BlockModelDispatcher.getInstance().getDispatch(block);
        int layer = model == null || model.getClass() == BlockModelEmpty.class ? NO_PASS : model.renderLayer();
        pass = layer == 0 || layer == 1 ? layer : NO_PASS;
        isBlockEntity = block.isEntityTile();
        needsGameThread = !isFromGame(block) || !isFromGame(block.getLogic()) || !isFromGame(model);
        canBeBuried = canBeBuried(block, model);
        neighbourBits = (byte) neighbourBits(block);
        fluid = fluid(block, model, fluids);
    }

    private static boolean canBeBuried(Block<?> block, BlockModel<?> blockModel) {
        // Subclasses can have other rules about which faces to draw.
        if (blockModel == null || blockModel.getClass() != BlockModelGeneric.class || blockModel.block != block)
            return false;
        var boxes = ((BlockModelGeneric<?>) blockModel).staticModel;
        if (boxes.getClass() != StaticBlockModelMojang.class || !(boxes instanceof BoxModel model)) return false;
        for (var box : model.btaopt$data().elements) {
            for (int face = 0; face < box.faces; face++) if (box.cullfaces[face] == null) return false;
        }
        return true;
    }

    private static int neighbourBits(Block<?> block) {
        if (block.getClass() != Block.class && !isFromGame(block)) return UNKNOWN;
        var logic = block.getLogic().getClass();
        // Models only ask these two methods and the fields of the block.
        var opacity = declarer(logic, "isSolidRender");
        var shade = declarer(logic, "getAmbientOcclusionStrength", WorldSource.class, TilePosc.class);
        if (!isFromGame(opacity)) return UNKNOWN;

        int bits = 0;
        if (block.solid()) bits |= SOLID;
        if (block.isSolidRender()) bits |= OPAQUE;
        if (block.isLitInteriorSurface) bits |= LIT_BY_NEIGHBOURS;
        if (shade == BlockLogic.class) bits |= block.isSolidRender() ? DARKENS : 0;
        else if (shade == BlockLogicLeavesBase.class) bits |= DARKENS_LIKE_LEAVES;
        else if (shade != BlockLogicGlowStone.class && shade != BlockLogicRubyglass.class) return UNKNOWN;

        boolean isOrdinary = opacity == BlockLogic.class && block.getClass() == Block.class;
        return isOrdinary && bits == (SOLID | OPAQUE | DARKENS) ? bits | WALL : bits;
    }

    /** What {@code BlockModelFluid.shouldSideBeRendered} asks the blocks around a fluid. */
    private static int fluid(Block<?> block, BlockModel<?> model, List<Material> fluids) {
        var logic = block.getLogic();
        if (block.getClass() != Block.class || !isFromGame(logic)) return OPEN;
        var material = block.getMaterial();
        if (model != null
                && model.getClass() == BlockModelFluid.class
                && (logic.getClass() == BlockLogicFluidStill.class
                        || logic.getClass() == BlockLogicFluidFlowing.class)) {
            if (!fluids.contains(material)) fluids.add(material);
            return fluids.indexOf(material) + 1;
        }
        return block.isSolidRender() && material != Materials.ICE ? HIDES_FLUID : OPEN;
    }

    boolean isFluid() {
        return fluid > 0;
    }

    /** Whether this fluid has no surface below the other block. */
    boolean continuesIn(BlockFacts above) {
        return above.fluid == fluid;
    }

    /** Whether this fluid has no side or bottom that touches the other block. */
    boolean isClosedBy(BlockFacts other) {
        return other.fluid == fluid || other.fluid == HIDES_FLUID;
    }

    /** The class with the code of a public method. */
    private static Class<?> declarer(Class<?> type, String method, Class<?>... parameters) {
        try {
            return type.getMethod(method, parameters).getDeclaringClass();
        } catch (NoSuchMethodException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static boolean isFromGame(Object object) {
        return object != null && isFromGame(object.getClass());
    }

    private static boolean isFromGame(Class<?> type) {
        String name = type.getName();
        return name.startsWith("net.minecraft.") || name.startsWith("org.useless.dragonfly.");
    }

    // ---- The table.

    /** Null until somebody needs it. */
    private static volatile BlockFacts[] table;

    private static volatile int modelVersion;

    /** By block id. */
    static BlockFacts[] table() {
        var known = table;
        if (known != null) return known;
        synchronized (BlockFacts.class) {
            if (table == null) table = readAll();
            return table;
        }
    }

    private static BlockFacts[] readAll() {
        var fluids = new ArrayList<Material>();
        var air = new BlockFacts(Blocks.AIR, fluids);
        var facts = new BlockFacts[BlockCells.ID_COUNT];
        for (int id = 0; id < facts.length; id++) {
            // BTA takes an id without a block for air, too.
            var block = Blocks.getBlock(id);
            facts[id] = block == Blocks.AIR ? air : new BlockFacts(block, fluids);
        }
        return facts;
    }

    /** Different after models or textures have changed. */
    public static int modelVersion() {
        return modelVersion;
    }

    /** Call this before models or textures change. */
    public static void forgetAll() {
        MeshScheduler.stopAll();
        table = null;
        modelVersion++;
    }
}
