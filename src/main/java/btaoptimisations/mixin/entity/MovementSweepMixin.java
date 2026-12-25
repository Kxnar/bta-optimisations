package btaoptimisations.mixin.entity;

import btaoptimisations.entity.PlainCollisionShape;
import btaoptimisations.startup.Audit;
import btaoptimisations.world.BlockCells;
import btaoptimisations.world.ChunkStreamer;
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
import net.minecraft.core.world.pos.TilePos;
import org.joml.primitives.AABBd;
import org.joml.primitives.AABBdc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * What an entity can bump into while it moves. BTA asks the world for the block in each of some seventy positions.
 * Most of them are air, or whole blocks at the edge that the entity does not reach. We read them from the columns
 * directly and only ask the blocks that are close enough. The list has the same entries in the same order.
 */
@Mixin(value = World.class, remap = false)
abstract class MovementSweepMixin {
    @Shadow
    @Final
    public List<AABBdc> collidingBoundingBoxes;

    @Shadow
    @Final
    private AABBd workingBox;

    @Shadow
    public abstract List<Entity> getCollidableEntitiesWithinAABB(AABBdc aabb);
    /** By block id: the box of each block that never changes it, or null. */
    @Unique
    private static final AABBd[] opt$bounds = new AABBd[BlockCells.ID_COUNT];

    /** By block id: the logic whose box is in {@link #opt$bounds}. Blocks can get another one. */
    @Unique
    private static final BlockLogic[] opt$measured = new BlockLogic[BlockCells.ID_COUNT];

    @Unique
    private final TilePos opt$position = new TilePos();

    @Unique
    private boolean opt$comparing;

    @Unique
    private static AABBd opt$bounds(int id, Block<?> block) {
        var logic = block.getLogic();
        if (opt$measured[id] != logic) {
            opt$bounds[id] = ((PlainCollisionShape) logic).btaopt$plain();
            opt$measured[id] = logic;
        }
        return opt$bounds[id];
    }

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
        // BTA, too, returns the same list every time.
        var found = collidingBoundingBoxes;
        found.clear();
        var position = opt$position;
        for (int x = minX; x <= maxX; x++)
            for (int z = minZ; z <= maxZ; z++) {
                Chunk column = provider.peek(x >> 4, z >> 4);
                for (int y = minY; y <= maxY; ) {
                    // y | 15 sets the lowest four bits, which gives the top of the section that y is in: 35 | 15 = 47.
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
                        position.set(x, y, z);
                        int meta = section.data == null ? 0 : section.data.get(x & 15, y & 15, z & 15);
                        if (block.collidesWithEntity(entity, world, position) && entity.collidesWithBlock(block, meta))
                            block.getCollisionAABBs(world, position, box, found);
                    }
                }
            }
        for (Entity other : getCollidableEntitiesWithinAABB(MathHelper.aabbGrow(box, 0.25, 0.25, 0.25, workingBox)))
            if (other != entity) {
                AABBdc solid = other.getCollisionAABB();
                if (solid != null && solid.intersectsAABB((AABBd) box)) found.add(solid);
            }
        if (Audit.ON) {
            var ours = new ArrayList<>(found);
            opt$comparing = true;
            try {
                Audit.check("boxes around moving entities", ours.equals(world.getCubes(entity, box)));
            } finally {
                opt$comparing = false;
            }
        }
        cir.setReturnValue(found);
    }
}
