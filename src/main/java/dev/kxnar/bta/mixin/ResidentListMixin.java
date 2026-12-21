package dev.kxnar.bta.mixin;

import dev.kxnar.bta.mesh.ResidentTerrain;
import java.nio.IntBuffer;
import java.util.Set;
import net.minecraft.client.render.terrain.*;
import org.lwjgl.opengl.GL41;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value=RenderList.class,remap=false)
abstract class ResidentListMixin {
    @Shadow @Final private VertexBuffer vertexBuffer;
    @Shadow @Final private Set<?> visibleEntries;
    @Shadow private boolean visibleEntriesUpdated;
    @Unique private final ResidentTerrain.Batch opt$batch=new ResidentTerrain.Batch();

    @Inject(method="remove",at=@At("RETURN"),require=2)
    private void opt$empty(VertexBuffer.Entry<?> entry,CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ() && ((RenderList<?>)(Object)this).size()==0) opt$batch.empty();
    }

    @Inject(method="draw",at=@At("HEAD"),cancellable=true)
    private void opt$invalidate(CallbackInfo ci) {
        if (visibleEntriesUpdated) {
            opt$batch.invalidate();
        } else if (visibleEntries.isEmpty() || opt$batch.fastDraw(vertexBuffer)) {
            ci.cancel();
        }
    }

    @Redirect(method="draw",at=@At(value="INVOKE",target=
            "Lorg/lwjgl/opengl/GL41;glMultiDrawArrays(ILjava/nio/IntBuffer;Ljava/nio/IntBuffer;)V"),allow=1)
    private void opt$submit(int mode,IntBuffer first,IntBuffer count) {
        if (!opt$batch.draw(vertexBuffer,mode,first,count)) GL41.glMultiDrawArrays(mode,first,count);
    }
}
