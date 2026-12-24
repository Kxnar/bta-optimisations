package fixture.mixin;

import fixture.PipelineTrace;
import java.util.Set;
import net.minecraft.client.render.terrain.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

abstract class PipelineWitness {
    @Mixin(value = ChunkRenderer.class, remap = false)
    abstract static class Dirty {
        @Inject(method = "setDirty", at = @At("RETURN"), allow = 1)
        private void mark(boolean dirty, CallbackInfo ci) {
            PipelineTrace.mark((ChunkRenderer) (Object) this, dirty);
        }

        @Inject(method = "reset", at = @At("HEAD"), allow = 1)
        private void resetAge(CallbackInfo ci) {
            PipelineTrace.mark((ChunkRenderer) (Object) this, false);
        }
    }

    @Mixin(value = ChunkRendererMultiDraw.class, remap = false)
    abstract static class Build {
        @Inject(method = "rebuild", at = @At("RETURN"), require = 3, allow = 3)
        private void record(boolean urgent, CallbackInfoReturnable<Boolean> cir) {
            PipelineTrace.rebuilt((ChunkRendererMultiDraw) (Object) this, urgent, cir.getReturnValueZ());
        }
    }

    @Mixin(value = TerrainRendererMultiDraw.class, remap = false)
    abstract static class Delete {
        @Inject(method = "chunkDeleted", at = @At("HEAD"), allow = 1)
        private void forget(ChunkRendererMultiDraw slot, CallbackInfo ci) {
            PipelineTrace.deleted(slot);
        }
    }

    @Mixin(value = RenderList.class, remap = false)
    abstract static class Draw {
        @Shadow
        @Final
        private Set<VertexBuffer.Entry<?>> visibleEntries;

        @Inject(
                method = "draw",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lorg/lwjgl/opengl/GL41;glMultiDrawArrays(ILjava/nio/IntBuffer;Ljava/nio/IntBuffer;)V"),
                allow = 1)
        private void submit(CallbackInfo ci) {
            PipelineTrace.draw(visibleEntries);
        }
    }
}
