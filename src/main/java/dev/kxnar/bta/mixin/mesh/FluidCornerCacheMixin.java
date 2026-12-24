package dev.kxnar.bta.mixin.mesh;

import dev.kxnar.bta.mesh.FluidCornerCache;
import net.minecraft.core.world.chunk.ChunkCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Keeps the {@link FluidCornerCache} with the copy of the world that a section is built from. */
@Mixin(value = ChunkCache.class, remap = false)
abstract class FluidCornerCacheMixin implements FluidCornerCache.Source {
    @Unique
    private FluidCornerCache opt$corners;

    public FluidCornerCache btaopt$corners(boolean create) {
        if (create && opt$corners == null) opt$corners = new FluidCornerCache();
        return opt$corners;
    }
}
