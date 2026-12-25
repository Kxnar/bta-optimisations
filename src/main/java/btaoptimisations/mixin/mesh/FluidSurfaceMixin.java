package btaoptimisations.mixin.mesh;

import btaoptimisations.mesh.FluidSurface;
import net.minecraft.core.world.chunk.ChunkCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Keeps a {@link FluidSurface} with each copy of the world that a section is built from. */
@Mixin(value = ChunkCache.class, remap = false)
abstract class FluidSurfaceMixin implements FluidSurface.Owner {
    @Unique
    private final FluidSurface opt$fluidSurface = new FluidSurface();

    @Override
    public FluidSurface btaopt$fluidSurface() {
        return opt$fluidSurface;
    }
}
