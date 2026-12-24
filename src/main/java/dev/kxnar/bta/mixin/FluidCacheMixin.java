package dev.kxnar.bta.mixin;

import dev.kxnar.bta.FluidCorners;
import net.minecraft.core.world.chunk.ChunkCache;
import org.spongepowered.asm.mixin.*;

@Mixin(value = ChunkCache.class, remap = false)
abstract class FluidCacheMixin implements FluidCorners.Source {
    @Unique
    private FluidCorners opt$corners;

    public FluidCorners btaopt$corners(boolean create) {
        if (create && opt$corners == null) opt$corners = new FluidCorners();
        return opt$corners;
    }
}
