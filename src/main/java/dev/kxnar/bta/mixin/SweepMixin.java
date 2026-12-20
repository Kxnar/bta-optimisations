package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Neighbourhood;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.*;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.pos.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

/** Leave Java's full collision sweep, including the extra border and all filters.
 * The immediately preceding lookup often resolved this same chunk. */
@Mixin(value=World.class,remap=false)
abstract class SweepMixin {
    @Unique private static final boolean opt$checkSweep=Boolean.getBoolean("btaopt.audit");
    @Unique private int opt$sweepReads;

    @Unique private static ChunkSection opt$part(World world,TilePosc p) {
        if (world.getClass()!=WorldClient.class || p.getClass()!=TilePos.class || !p.inBounds(world)
                || p.y()>=256 || !(world.getChunkProvider() instanceof Neighbourhood provider)) return null;
        Chunk c=provider.btaopt$current(p.x()>>4,p.z()>>4);
        if (c==null || c.getClass()!=Chunk.class) return null;
        var s=c.getSection(p.y()>>4);
        return s.getClass()==ChunkSection.class ? s : null;
    }

    @Redirect(method="getCubes",at=@At(value="INVOKE",target=
        "Lnet/minecraft/core/world/World;getBlockType(Lnet/minecraft/core/world/pos/TilePosc;)Lnet/minecraft/core/block/Block;"),allow=1)
    private Block<?> opt$solid(World world,TilePosc p) {
        var section=opt$part(world,p);
        if (section==null) return world.getBlockType(p);
        int index=(p.y()&15)<<8 | (p.z()&15)<<4 | (p.x()&15);
        var block=Blocks.getBlock(section.blocks==null ? 0 : section.blocks[index]&0x3fff);
        if (opt$checkSweep && block!=world.getBlockType(p)) throw new AssertionError("sweep block mismatch");
        return block;
    }

    @Redirect(method="getCubes",at=@At(value="INVOKE",target=
        "Lnet/minecraft/core/world/World;getBlockData(Lnet/minecraft/core/world/pos/TilePosc;)I"),allow=1)
    private int opt$metadata(World world,TilePosc p) {
        var section=opt$part(world,p);
        if (section==null) return world.getBlockData(p);
        int meta=section.blocks==null || section.data==null ? 0 :
                section.data.get(p.x()&15,p.y()&15,p.z()&15);
        if (opt$checkSweep) {
            if (meta!=world.getBlockData(p)) throw new AssertionError("sweep metadata mismatch");
            if (++opt$sweepReads==50000) System.out.println("AUDIT exact sweep reads=50000");
        }
        return meta;
    }
}
