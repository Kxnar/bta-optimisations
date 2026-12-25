package btaoptimisations.mixin.worldgen;

import btaoptimisations.world.ChunkMemoryPool;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;
import net.minecraft.core.world.generate.chunk.perlin.TerrainGeneratorLerp;
import net.minecraft.core.world.generate.chunk.perlin.nether.TerrainGeneratorNether;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * BTA keeps what fluid the ocean of a column has until it is given another chunk. One from the
 * {@link ChunkMemoryPool} can be the same object as last time, but somewhere else.
 */
@Mixin(value = TerrainGeneratorNether.class, remap = false)
abstract class NetherOceanMixin extends TerrainGeneratorLerp {
    @Shadow
    @Final
    private ThreadLocal<Chunk> lastChunk;

    private NetherOceanMixin(World world) {
        super(world);
    }

    @Override
    public ChunkGeneratorResult generateTerrain(Chunk chunk, double[] density) {
        lastChunk.set(null);
        return super.generateTerrain(chunk, density);
    }
}
