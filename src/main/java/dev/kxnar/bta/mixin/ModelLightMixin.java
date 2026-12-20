package dev.kxnar.bta.mixin;

import net.minecraft.client.render.LightingCache;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.util.helper.LightIndexHelper;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.pos.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=LightingCache.class,remap=false)
abstract class ModelLightMixin {
    @Unique private static final boolean opt$verifyModelLight=Boolean.getBoolean("btaopt.audit");
    @Unique private static int opt$combinedLights;

    // A single section lookup can answer the light and interior-surface
    // questions together. Keep BTA's full six-neighbour rule on a positive.
    @Redirect(method="getLightIndex",at=@At(value="INVOKE",target=
        "Lnet/minecraft/core/world/WorldSource;getLightIndex(Lnet/minecraft/core/world/pos/TilePosc;I)B"),allow=1)
    private byte opt$combined(WorldSource world,TilePosc pos,int emission) {
        if (world.getClass()==ChunkCache.class && pos.getClass()==TilePos.class
                && pos.inBounds(world) && pos.y()<256 && ((ChunkCache)world).isChunkLoaded(pos)) {
            Chunk chunk=((ChunkCache)world).getChunk(pos);
            if (chunk.getClass()==Chunk.class) {
                ChunkSection part=chunk.getSection(pos.y()>>4);
                if (part.getClass()==ChunkSection.class) {
                    int i=((pos.y()&15)<<8)|((pos.z()&15)<<4)|(pos.x()&15);
                    int id=part.blocks==null ? 0 : part.blocks[i]&0x3fff;
                    if (!Blocks.getBlock(id).isLitInteriorSurface) {
                        byte light=part.lightData==null ? 0 : part.lightData[i];
                        byte result=LightIndexHelper.max(light,(byte)emission);
                        if (opt$verifyModelLight) {
                            if (result!=world.getLightIndex(pos,emission)) throw new AssertionError("model light");
                            if (++opt$combinedLights==10000) System.out.println("AUDIT combined model lights=10000");
                        }
                        return result;
                    }
                }
            }
        }
        return world.getLightIndex(pos,emission);
    }
}
