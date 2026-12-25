package btaoptimisations.mixin.mesh;

import btaoptimisations.mesh.MeshScratch;
import btaoptimisations.threads.Worker;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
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

/**
 * The copy of the world that a section is built from, on a worker. It may only use the columns that the worker was
 * given, and must not change anything. When a model needs something that is missing, {@link MeshScratch#needsGameThread}
 * makes the game thread build the section instead.
 */
@Mixin(value = ChunkCache.class, remap = false)
abstract class WorkerChunkCacheMixin {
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
    private Chunk opt$column(World world, ChunkPosc pos, boolean priority) {
        Chunk held = MeshScratch.column(pos);
        return held != null ? held : world.getChunk(pos, priority);
    }

    /** A value that has not been worked out yet is minus infinity. */
    @Unique
    private double opt$climate(double value) {
        if (value == Double.NEGATIVE_INFINITY) throw MeshScratch.needsGameThread();
        return value;
    }

    /** Where this block column is in the climate of its column of chunks, which goes along z first. */
    @Unique
    private static int opt$cellOf(TilePosc pos) {
        return (pos.x() & 15) * 16 + (pos.z() & 15);
    }

    @WrapMethod(method = "getBlockTemperature")
    private double opt$temperature(TilePosc pos, Operation<Double> original) {
        if (Worker.current() != null) return opt$climate(getChunk(pos).temperature[opt$cellOf(pos)]);
        return original.call(pos);
    }

    @WrapMethod(method = "getBlockHumidity")
    private double opt$humidity(TilePosc pos, Operation<Double> original) {
        if (Worker.current() != null) return opt$climate(getChunk(pos).humidity[opt$cellOf(pos)]);
        return original.call(pos);
    }

    @WrapMethod(method = "getBlockVariety")
    private double opt$variety(TilePosc pos, Operation<Double> original) {
        if (Worker.current() != null) return opt$climate(getChunk(pos).variety[opt$cellOf(pos)]);
        return original.call(pos);
    }

    @WrapMethod(method = "getBlockBiome")
    private Biome opt$biome(TilePosc pos, Operation<Biome> original) {
        if (Worker.current() != null && pos.y() >= 0 && pos.y() <= 255) {
            Biome biome = getChunk(pos).getBlockBiome(pos.x() & 15, pos.y(), pos.z() & 15);
            if (biome == null) throw MeshScratch.needsGameThread();
            return biome;
        }
        return original.call(pos);
    }

    /** BTA would create a block entity that is missing. */
    @WrapMethod(method = "getTileEntity")
    private TileEntity opt$tile(TilePosc pos, Operation<TileEntity> original) {
        if (Worker.current() != null) {
            TileEntity tile = getChunk(pos).tileEntityMap.get(new ChunkTilePos(pos.x() & 15, pos.y(), pos.z() & 15));
            if (tile == null || tile.isInvalid()) throw MeshScratch.needsGameThread();
            return tile;
        }
        return original.call(pos);
    }
}
