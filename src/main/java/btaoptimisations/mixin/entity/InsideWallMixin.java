package btaoptimisations.mixin.entity;

import btaoptimisations.startup.Audit;
import btaoptimisations.world.BlockCells;
import btaoptimisations.world.ChunkStreamer;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.util.helper.MathHelper;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.TilePos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Whether an entity's head is in a wall. BTA asks the world about eight corners around the eyes, in every tick
 * and for every entity. Mostly they are in one or two blocks, and those are air.
 */
@Mixin(value = Entity.class, remap = false)
abstract class InsideWallMixin {
    @Shadow
    public World world;

    @Shadow
    public double x, y, z;

    @Shadow
    public float bbWidth;

    @Shadow
    public abstract float getHeadHeight();

    @Unique
    private static boolean opt$comparing;

    @Unique
    private static boolean opt$isAir(ChunkStreamer provider, int x, int y, int z) {
        if (y < 0 || y > 255) return false;
        Chunk chunk = provider.peek(x >> 4, z >> 4);
        if (chunk == null || chunk.getClass() != Chunk.class) return false;
        short[] blocks = chunk.getSection(y >> 4).blocks;
        return blocks == null || (blocks[BlockCells.index(x, y, z)] & BlockCells.ID_MASK) == 0;
    }

    @Inject(method = "isInWall", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$corners(CallbackInfoReturnable<Boolean> cir) {
        if (opt$comparing
                || world == null
                || world.getClass() != WorldClient.class
                || !(world.getChunkProvider() instanceof ChunkStreamer provider)) return;
        float halfWidth = bbWidth * 0.45F, halfHeight = 0.05F;
        double eyes = y + getHeadHeight();
        int x0 = MathHelper.floor(x + -halfWidth),
                x1 = MathHelper.floor(x + halfWidth),
                y0 = MathHelper.floor(eyes + -halfHeight),
                y1 = MathHelper.floor(eyes + halfHeight);
        int z0 = MathHelper.floor(z + -halfWidth), z1 = MathHelper.floor(z + halfWidth);
        boolean inWall = false;
        // The lowest three bits of i say which corner it is: 1 stands for the larger x, 2 for the larger y, 4 for the
        // larger z. So corner 5 = 4 + 1 is at x1, y0, z1. If x0 and x1 are the same block, one of them is enough.
        for (int i = 0; i < 8 && !inWall; i++) {
            if ((i & 1) != 0 && x1 == x0 || (i & 2) != 0 && y1 == y0 || (i & 4) != 0 && z1 == z0) continue;
            int cornerX = (i & 1) == 0 ? x0 : x1, cornerY = (i & 2) == 0 ? y0 : y1, cornerZ = (i & 4) == 0 ? z0 : z1;
            inWall = !opt$isAir(provider, cornerX, cornerY, cornerZ)
                    && world.shouldBlockSuffocateEntities(
                            new TilePos(cornerX, cornerY, cornerZ), ((Entity) (Object) this).getClass());
        }
        if (Audit.ON) {
            opt$comparing = true;
            try {
                Audit.check("entities in walls", ((Entity) (Object) this).isInWall() == inWall);
            } finally {
                opt$comparing = false;
            }
        }
        cir.setReturnValue(inWall);
    }
}
