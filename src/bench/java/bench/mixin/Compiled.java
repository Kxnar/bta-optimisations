package bench.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = net.minecraft.client.render.terrain.ChunkRenderer.class, remap = false)
public interface Compiled {
    @Accessor("compiled")
    boolean bench$compiled();
}
