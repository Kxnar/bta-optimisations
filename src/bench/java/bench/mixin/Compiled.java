package bench.mixin;

import net.minecraft.client.render.terrain.ChunkRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = ChunkRenderer.class, remap = false)
public interface Compiled {
    @Accessor("compiled")
    boolean bench$compiled();
}
