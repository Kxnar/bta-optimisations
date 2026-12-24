package dev.kxnar.bta.mixin.entity;

import dev.kxnar.bta.world.BlockCells;
import dev.kxnar.bta.world.ChunkStreamer;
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
    private static final boolean opt$audit = Boolean.getBoolean("btaopt.audit");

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
            in = !opt$isAir(provider, cx, cy, cz)
                    && world.shouldBlockSuffocateEntities(new TilePos(cx, cy, cz), ((Entity) (Object) this).getClass());
        }
        if (opt$audit) {
            opt$comparing = true;
            try {
                if (((Entity) (Object) this).isInWall() != in) throw new AssertionError("wall differs");
            } finally {
                opt$comparing = false;
            }
        }
        cir.setReturnValue(in);
    }
}
