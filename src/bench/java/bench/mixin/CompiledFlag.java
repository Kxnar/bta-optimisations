package bench.mixin;

import net.minecraft.client.render.terrain.ChunkRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Whether a section has been drawn since it moved to where it is now. */
@Mixin(value = ChunkRenderer.class, remap = false)
public interface CompiledFlag {
    @Accessor("compiled")
    boolean bench$isCompiled();
}
