package dev.kxnar.bta.mixin.mesh;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.mesh.MeshScratch;
import dev.kxnar.bta.threads.Worker;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.world.World;
import net.minecraft.core.world.biome.Biome;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkCache;
import net.minecraft.core.world.pos.ChunkPosc;
import net.minecraft.core.world.pos.ChunkTilePos;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Lets a worker look at the columns it was given without going through the live world. */
@Mixin(value = ChunkCache.class, remap = false)
abstract class MeshCacheMixin {
    @Shadow
    public abstract Chunk getChunk(TilePosc pos);

    @Redirect(
            method =
                    "<init>(Lnet/minecraft/core/world/World;Lnet/minecraft/core/world/pos/TilePos;Lnet/minecraft/core/world/pos/TilePos;Z)V",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/World;getChunk(Lnet/minecraft/core/world/pos/ChunkPosc;Z)Lnet/minecraft/core/world/chunk/Chunk;"),
            allow = 1)
    private Chunk opt$column(World world, ChunkPosc at, boolean priority) {
        Chunk held = MeshScratch.column(at);
        return held != null ? held : world.getChunk(at, priority);
    }

    @Unique
    private double opt$climate(double value) {
        if (value == Double.NEGATIVE_INFINITY) throw MeshScratch.defer();
        return value;
    }

    @WrapMethod(method = "getBlockTemperature")
    private double opt$temperature(TilePosc p, Operation<Double> original) {
        if (Worker.current() != null) return opt$climate(getChunk(p).temperature[(p.x() & 15) * 16 + (p.z() & 15)]);
        return original.call(p);
    }

    @WrapMethod(method = "getBlockHumidity")
    private double opt$humidity(TilePosc p, Operation<Double> original) {
        if (Worker.current() != null) return opt$climate(getChunk(p).humidity[(p.x() & 15) * 16 + (p.z() & 15)]);
        return original.call(p);
    }

    @WrapMethod(method = "getBlockVariety")
    private double opt$variety(TilePosc p, Operation<Double> original) {
        if (Worker.current() != null) return opt$climate(getChunk(p).variety[(p.x() & 15) * 16 + (p.z() & 15)]);
        return original.call(p);
    }

    @WrapMethod(method = "getBlockBiome")
    private Biome opt$biome(TilePosc p, Operation<Biome> original) {
        if (Worker.current() != null && p.y() >= 0 && p.y() <= 255) {
            Biome biome = getChunk(p).getBlockBiome(p.x() & 15, p.y(), p.z() & 15);
            if (biome == null) throw MeshScratch.defer();
            return biome;
        }
        return original.call(p);
    }

    // The original creates a missing tile entity.
    @WrapMethod(method = "getTileEntity")
    private TileEntity opt$tile(TilePosc p, Operation<TileEntity> original) {
        if (Worker.current() != null) {
            TileEntity tile = getChunk(p).tileEntityMap.get(new ChunkTilePos(p.x() & 15, p.y(), p.z() & 15));
            if (tile == null || tile.isInvalid()) throw MeshScratch.defer();
            return tile;
        }
        return original.call(p);
    }
}
