package dev.kxnar.bta.mixin.entity;

import dev.kxnar.bta.entity.PlainCollisionShape;
import dev.kxnar.bta.world.BlockCells;
import dev.kxnar.bta.world.ChunkStreamer;
import dev.kxnar.bta.world.LoadedChunkLookup;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.BlockLogic;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.util.helper.MathHelper;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;
import org.joml.primitives.AABBd;
import org.joml.primitives.AABBdc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Leave Java's full collision sweep, including the extra border and all filters.
 * The immediately preceding lookup often resolved this same chunk. */
@Mixin(value = World.class, remap = false)
abstract class SweepMixin {
    @Unique
    private static final boolean opt$checkSweep = Boolean.getBoolean("btaopt.audit");

    @Unique
    private int opt$sweepReads;

    @Unique
    private static ChunkSection opt$part(World world, TilePosc pos) {
        if (world.getClass() != WorldClient.class
                || pos.getClass() != TilePos.class
                || !pos.inBounds(world)
                || pos.y() >= 256
                || !(world.getChunkProvider() instanceof LoadedChunkLookup provider)) return null;
        Chunk chunk = provider.btaopt$current(pos.x() >> 4, pos.z() >> 4);
        if (chunk == null || chunk.getClass() != Chunk.class) return null;
        var section = chunk.getSection(pos.y() >> 4);
        return section.getClass() == ChunkSection.class ? section : null;
    }

    @Redirect(
            method = "getCubes",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/World;getBlockType(Lnet/minecraft/core/world/pos/TilePosc;)Lnet/minecraft/core/block/Block;"),
            allow = 1)
    private Block<?> opt$solid(World world, TilePosc pos) {
        var section = opt$part(world, pos);
        if (section == null) return world.getBlockType(pos);
        int index = BlockCells.index(pos.x(), pos.y(), pos.z());
        var block = Blocks.getBlock(BlockCells.id(section.blocks, index));
        if (opt$checkSweep && block != world.getBlockType(pos)) throw new AssertionError("sweep block mismatch");
        return block;
    }

    @Redirect(
            method = "getCubes",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/World;getBlockData(Lnet/minecraft/core/world/pos/TilePosc;)I"),
            allow = 1)
    private int opt$metadata(World world, TilePosc pos) {
        var section = opt$part(world, pos);
        if (section == null) return world.getBlockData(pos);
        int meta = section.blocks == null || section.data == null
                ? 0
                : section.data.get(pos.x() & 15, pos.y() & 15, pos.z() & 15);
        if (opt$checkSweep) {
            if (meta != world.getBlockData(pos)) throw new AssertionError("sweep metadata mismatch");
            if (++opt$sweepReads == 50000) System.out.println("AUDIT exact sweep reads=50000");
        }
        return meta;
    }

    @Shadow
    @Final
    public List<AABBdc> collidingBoundingBoxes;

    @Shadow
    @Final
    private AABBd workingBox;

    @Shadow
    public abstract List<Entity> getCollidableEntitiesWithinAABB(AABBdc aabb);
    // By the number of the block.
    @Unique
    private static final BlockLogic[] opt$known = new BlockLogic[BlockCells.ID_COUNT];

    @Unique
    private static final AABBd[] opt$bounds = new AABBd[BlockCells.ID_COUNT];

    @Unique
    private final TilePos opt$cell = new TilePos();

    @Unique
    private boolean opt$comparing;

    @Unique
    private int opt$sweeps;

    @Unique
    private static AABBd opt$bounds(int id, Block<?> block) {
        var logic = block.getLogic();
        if (opt$known[id] != logic) {
            opt$bounds[id] = ((PlainCollisionShape) logic).btaopt$plain();
            opt$known[id] = logic;
        }
        return opt$bounds[id];
    }

    /**
     * The same list from the arrays of the columns. Most of some seventy cells are air, or whole blocks
     * at the border that the box does not reach, and nobody has to be asked about those.
     */
    @Inject(method = "getCubes", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$sweep(Entity entity, AABBdc box, CallbackInfoReturnable<List<AABBdc>> cir) {
        var world = (World) (Object) this;
        if (opt$comparing
                || world.getClass() != WorldClient.class
                || box.getClass() != AABBd.class
                || !(world.getChunkProvider() instanceof ChunkStreamer provider)) return;
        int minX = MathHelper.floor(box.minX()) - 1, maxX = MathHelper.floor(box.maxX() + 1.0);
        int minZ = MathHelper.floor(box.minZ()) - 1, maxZ = MathHelper.floor(box.maxZ() + 1.0);
        // Far outside, or a box so large that somebody has made a mistake.
        if (minX < -30_000_000
                || maxX > 30_000_000
                || minZ < -30_000_000
                || maxZ > 30_000_000
                || maxX - minX > 64
                || maxZ - minZ > 64) return;
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++)
            for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                var chunk = provider.peek(cx, cz);
                if (chunk == null || chunk.getClass() != Chunk.class) return;
            }
        int minY = Math.max(0, MathHelper.floor(box.minY()) - 1);
        int maxY = Math.min(Math.min(256, world.getHeightBlocks()) - 1, MathHelper.floor(box.maxY() + 1.0));
        var found = collidingBoundingBoxes;
        found.clear();
        var at = opt$cell;
        for (int x = minX; x <= maxX; x++)
            for (int z = minZ; z <= maxZ; z++) {
                Chunk column = provider.peek(x >> 4, z >> 4);
                for (int y = minY; y <= maxY; ) {
                    int end = Math.min(maxY, y | 15);
                    var section = column.getSection(y >> 4);
                    short[] blocks = section.blocks;
                    if (blocks == null) {
                        y = end + 1;
                        continue;
                    }
                    for (int index = BlockCells.index(x, y, z); y <= end; y++, index += 256) {
                        int id = blocks[index] & BlockCells.ID_MASK;
                        if (id == 0) continue;
                        var block = Blocks.getBlock(id);
                        var bounds = opt$bounds(id, block);
                        if (bounds != null
                                && (box.maxX() <= bounds.minX + x
                                        || box.minX() >= bounds.maxX + x
                                        || box.maxZ() <= bounds.minZ + z
                                        || box.minZ() >= bounds.maxZ + z
                                        || box.maxY() <= bounds.minY + y
                                        || box.minY() >= bounds.maxY + y)) continue;
                        at.set(x, y, z);
                        int meta = section.data == null ? 0 : section.data.get(x & 15, y & 15, z & 15);
                        if (block.collidesWithEntity(entity, world, at) && entity.collidesWithBlock(block, meta))
                            block.getCollisionAABBs(world, at, box, found);
                    }
                }
            }
        for (Entity other : getCollidableEntitiesWithinAABB(MathHelper.aabbGrow(box, 0.25, 0.25, 0.25, workingBox)))
            if (other != entity) {
                AABBdc solid = other.getCollisionAABB();
                if (solid != null && solid.intersectsAABB((AABBd) box)) found.add(solid);
            }
        if (opt$checkSweep) {
            var mine = new ArrayList<>(found);
            opt$comparing = true;
            try {
                if (!mine.equals(world.getCubes(entity, box))) throw new AssertionError("sweep differs");
            } finally {
                opt$comparing = false;
            }
            if (++opt$sweeps == 5000) System.out.println("AUDIT exact sweeps=5000");
        }
        cir.setReturnValue(found);
    }

    /** The eight corners around an entity's eyes are usually in one or two cells, most often of air. */
    @Mixin(value = Entity.class, remap = false)
    abstract static class Walls {
        @Shadow
        public World world;

        @Shadow
        public double x, y, z;

        @Shadow
        public float bbWidth;

        @Shadow
        public abstract float getHeadHeight();

        @Unique
        private static final boolean opt$checkWalls = Boolean.getBoolean("btaopt.audit");

        @Unique
        private static boolean opt$twice;

        @Unique
        private static boolean opt$open(ChunkStreamer provider, int x, int y, int z) {
            if (y < 0 || y > 255) return false;
            Chunk chunk = provider.peek(x >> 4, z >> 4);
            if (chunk == null || chunk.getClass() != Chunk.class) return false;
            short[] blocks = chunk.getSection(y >> 4).blocks;
            return blocks == null || (blocks[BlockCells.index(x, y, z)] & BlockCells.ID_MASK) == 0;
        }

        @Inject(method = "isInWall", at = @At("HEAD"), cancellable = true, allow = 1)
        private void opt$corners(CallbackInfoReturnable<Boolean> cir) {
            if (opt$twice
                    || world == null
                    || world.getClass() != WorldClient.class
                    || !(world.getChunkProvider() instanceof ChunkStreamer provider)) return;
            float wide = bbWidth * 0.45F, high = 0.05F;
            double eyes = y + getHeadHeight();
            int x0 = MathHelper.floor(x + -wide),
                    x1 = MathHelper.floor(x + wide),
                    y0 = MathHelper.floor(eyes + -high),
                    y1 = MathHelper.floor(eyes + high);
            int z0 = MathHelper.floor(z + -wide), z1 = MathHelper.floor(z + wide);
            boolean in = false;
            for (int i = 0; i < 8 && !in; i++) {
                if ((i & 1) != 0 && x1 == x0 || (i & 2) != 0 && y1 == y0 || (i & 4) != 0 && z1 == z0) continue;
                int cx = (i & 1) == 0 ? x0 : x1, cy = (i & 2) == 0 ? y0 : y1, cz = (i & 4) == 0 ? z0 : z1;
                in = !opt$open(provider, cx, cy, cz)
                        && world.shouldBlockSuffocateEntities(
                                new TilePos(cx, cy, cz), ((Entity) (Object) this).getClass());
            }
            if (opt$checkWalls) {
                opt$twice = true;
                try {
                    if (((Entity) (Object) this).isInWall() != in) throw new AssertionError("wall differs");
                } finally {
                    opt$twice = false;
                }
            }
            cir.setReturnValue(in);
        }
    }
}
