package fixture.mixin;

import fixture.Lifecycle;
import fixture.QuitTrial;
import java.io.IOException;
import net.minecraft.client.render.terrain.ChunkRenderer;
import net.minecraft.client.render.terrain.RenderList;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.save.mcregion.RegionFile;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

abstract class LifecycleWitness {
    @Mixin(value = ChunkRenderer.class, remap = false)
    abstract static class Slot implements Lifecycle.Section {
        @Shadow
        protected boolean compiled;

        @Shadow
        @Final
        protected TilePos pos;

        public boolean ready(int x, int y, int z) {
            return compiled && pos.x == x * 16 && pos.y == y * 16 && pos.z == z * 16;
        }
    }

    @Mixin(value = RenderList.class, remap = false)
    abstract static class Draw {
        @Inject(
                method = "draw",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lorg/lwjgl/opengl/GL41;glMultiDrawArrays(ILjava/nio/IntBuffer;Ljava/nio/IntBuffer;)V"),
                allow = 1)
        private void terrain(CallbackInfo ci) {
            Lifecycle.draw();
        }
    }

    @Mixin(value = RegionFile.class, remap = false)
    abstract static class Write {
        @Inject(method = "setChunkTimestamp", at = @At("HEAD"), allow = 1)
        private void broken(CallbackInfo ci) throws IOException {
            if (QuitTrial.failWrite()) throw new IOException("fixture timestamp fault");
        }

        @Inject(method = "setChunkTimestamp", at = @At("RETURN"), allow = 1)
        private void committed(CallbackInfo ci) {
            Lifecycle.lastWrite = System.nanoTime();
        }
    }
}
