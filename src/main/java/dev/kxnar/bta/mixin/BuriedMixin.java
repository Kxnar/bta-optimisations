package dev.kxnar.bta.mixin;

import dev.kxnar.bta.mesh.*;
import net.minecraft.client.render.block.model.generic.BlockModelGeneric;
import net.minecraft.client.render.tessellator.TessellatorGeneral;
import net.minecraft.client.render.texture.stitcher.IconCoordinate;
import net.minecraft.core.block.*;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.pos.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.useless.dragonfly.models.block.StaticBlockModel;
import org.useless.dragonfly.models.block.mojang.StaticBlockModelMojang;

@Mixin(value=BlockModelGeneric.class,remap=false)
abstract class BuriedMixin {
    @Unique private static final boolean opt$checkHidden=Boolean.getBoolean("btaopt.audit");
    @Unique private static int opt$hidden;

    // Rendering is already in BTA's live loop, after model resolution, metadata,
    // pass selection and any tile callback. Reject only faces whose six possible
    // adjacent samples are the exact same opaque block in this section.
    @Unique private static boolean opt$buried(BlockModelGeneric<?> source,StaticBlockModel model,WorldSource world,TilePosc p) {
        if (source.getClass()!=BlockModelGeneric.class || model.getClass()!=StaticBlockModelMojang.class
                || world.getClass()!=ChunkCache.class || p.getClass()!=TilePos.class) return false;
        int x=p.x()&15,y=p.y()&15,z=p.z()&15;
        if (x==0 || x==15 || y==0 || y==15 || z==0 || z==15 || p.y()<0 || p.y()+1>=world.getHeightBlocks())
            return false;
        ChunkCache cache=(ChunkCache)world;
        if (!cache.isChunkLoaded(p)) return false;
        Chunk chunk=cache.getChunk(p);
        if (chunk.getClass()!=Chunk.class) return false;
        ChunkSection section=chunk.getSection(p.y()>>4);
        if (section.getClass()!=ChunkSection.class || section.blocks==null || section.blocks.length!=4096) return false;
        short[] ids=section.blocks;
        int i=(y<<8)|(z<<4)|x;
        int current=ids[i]&0x3fff;
        if (current==0 || (((ids[i-1]^current) | (ids[i+1]^current) | (ids[i-16]^current)
                | (ids[i+16]^current) | (ids[i-256]^current) | (ids[i+256]^current)) & 0x3fff)!=0) return false;
        Block<?> block=source.block;
        return block.getClass()==Block.class && Blocks.getBlock(current)==block && (source.forceCullSelf || Cubes.opaque(block))
                && model instanceof CompiledView view && view.btaopt$cullable();
    }

    @Redirect(method="renderAttached",at=@At(value="INVOKE",target=
        "Lorg/useless/dragonfly/models/block/StaticBlockModel;renderAttached(Lnet/minecraft/client/render/block/model/generic/BlockModelGeneric;Lnet/minecraft/client/render/tessellator/TessellatorGeneral;Lnet/minecraft/core/world/WorldSource;Lnet/minecraft/core/world/pos/TilePosc;IIIDDDZZLnet/minecraft/client/render/texture/stitcher/IconCoordinate;)Z"),allow=1)
    private boolean opt$draw(StaticBlockModel model,BlockModelGeneric<?> source,TessellatorGeneral out,
            WorldSource world,TilePosc pos,int rx,int ry,int rz,double x,double y,double z,
            boolean lock,boolean cull,IconCoordinate override) {
        if (cull && (rx|ry|rz)==0 && opt$buried(source,model,world,pos)) {
            if (opt$checkHidden) {
                if (model.renderAttached(source,out,world,pos,rx,ry,rz,x,y,z,lock,true,override))
                    throw new AssertionError("hidden model emitted a face");
                if (++opt$hidden==1000) System.out.println("AUDIT buried cubes=1000");
            }
            return false;
        }
        return model.renderAttached(source,out,world,pos,rx,ry,rz,x,y,z,lock,cull,override);
    }
}
