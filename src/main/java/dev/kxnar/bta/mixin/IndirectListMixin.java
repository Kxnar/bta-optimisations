package dev.kxnar.bta.mixin;

import dev.kxnar.bta.IndirectCommands;
import java.nio.IntBuffer;
import net.minecraft.client.render.terrain.*;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import org.lwjgl.opengl.GL41;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=RenderList.class,remap=false)
abstract class IndirectListMixin {
    @Shadow @Final private VertexConfig<?> vertexConfig;
    @Shadow private boolean visibleEntriesUpdated;
    @Unique private final IndirectCommands opt$commands=new IndirectCommands();

    @Inject(method="draw",at=@At("HEAD"),allow=1)
    private void opt$invalidate(CallbackInfo ci) {
        if (visibleEntriesUpdated) opt$commands.invalidate();
    }

    @Redirect(method="draw",at=@At(value="INVOKE",target=
            "Lorg/lwjgl/opengl/GL41;glMultiDrawArrays(ILjava/nio/IntBuffer;Ljava/nio/IntBuffer;)V"),allow=1)
    private void opt$draw(int mode,IntBuffer first,IntBuffer count) {
        if (vertexConfig.getClass()==TessellatorTerrainImpl.TerrainVertexConfig.class
                && opt$commands.draw(mode,first,count)) return;
        GL41.glMultiDrawArrays(mode,first,count);
    }
}
