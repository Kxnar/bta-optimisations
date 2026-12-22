package dev.kxnar.bta.mixin;

import dev.kxnar.bta.mesh.Scratch;
import dev.kxnar.bta.site.Worker;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.world.World;
import net.minecraft.core.world.biome.Biome;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.pos.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Lets a worker look at the columns it was given without going through the live world. */
@Mixin(value=ChunkCache.class,remap=false)
abstract class MeshCacheMixin {
    @Shadow public abstract Chunk getChunk(TilePosc pos);

    @Redirect(method="<init>(Lnet/minecraft/core/world/World;Lnet/minecraft/core/world/pos/TilePos;Lnet/minecraft/core/world/pos/TilePos;Z)V",
            at=@At(value="INVOKE",target="Lnet/minecraft/core/world/World;getChunk(Lnet/minecraft/core/world/pos/ChunkPosc;Z)Lnet/minecraft/core/world/chunk/Chunk;"),allow=1)
    private Chunk opt$column(World world,ChunkPosc at,boolean priority) {
        Chunk held=Scratch.column(at);
        return held!=null?held:world.getChunk(at,priority);
    }

    @Unique private double opt$climate(double value) {
        if (value==Double.NEGATIVE_INFINITY) throw Scratch.defer();
        return value;
    }

    @Inject(method="getBlockTemperature",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$temperature(TilePosc p,CallbackInfoReturnable<Double> cir) {
        if (Worker.current()!=null) cir.setReturnValue(opt$climate(getChunk(p).temperature[(p.x()&15)*16+(p.z()&15)]));
    }
    @Inject(method="getBlockHumidity",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$humidity(TilePosc p,CallbackInfoReturnable<Double> cir) {
        if (Worker.current()!=null) cir.setReturnValue(opt$climate(getChunk(p).humidity[(p.x()&15)*16+(p.z()&15)]));
    }
    @Inject(method="getBlockVariety",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$variety(TilePosc p,CallbackInfoReturnable<Double> cir) {
        if (Worker.current()!=null) cir.setReturnValue(opt$climate(getChunk(p).variety[(p.x()&15)*16+(p.z()&15)]));
    }
    @Inject(method="getBlockBiome",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$biome(TilePosc p,CallbackInfoReturnable<Biome> cir) {
        if (Worker.current()==null || p.y()<0 || p.y()>255) return;
        Biome biome=getChunk(p).getBlockBiome(p.x()&15,p.y(),p.z()&15);
        if (biome==null) throw Scratch.defer();
        cir.setReturnValue(biome);
    }

    // The original creates a missing tile entity.
    @Inject(method="getTileEntity",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$tile(TilePosc p,CallbackInfoReturnable<TileEntity> cir) {
        if (Worker.current()==null) return;
        TileEntity tile=getChunk(p).tileEntityMap.get(new ChunkTilePos(p.x()&15,p.y(),p.z()&15));
        if (tile==null || tile.isInvalid()) throw Scratch.defer();
        cir.setReturnValue(tile);
    }
}
