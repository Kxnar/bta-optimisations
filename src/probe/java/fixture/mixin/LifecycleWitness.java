package fixture.mixin;

import fixture.Lifecycle;
import net.minecraft.client.render.terrain.RenderList;
import net.minecraft.core.world.save.mcregion.RegionFile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

abstract class LifecycleWitness {
    @Mixin(value = net.minecraft.client.render.terrain.ChunkRenderer.class, remap = false)
    abstract static class Slot implements Lifecycle.Section {
        @org.spongepowered.asm.mixin.Shadow
        protected boolean compiled;

        @org.spongepowered.asm.mixin.Shadow
        @org.spongepowered.asm.mixin.Final
        protected net.minecraft.core.world.pos.TilePos pos;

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
        private void broken(CallbackInfo ci) throws java.io.IOException {
            if (fixture.QuitTrial.failWrite()) throw new java.io.IOException("fixture timestamp fault");
        }

        @Inject(method = "setChunkTimestamp", at = @At("RETURN"), allow = 1)
        private void committed(CallbackInfo ci) {
            Lifecycle.lastWrite = System.nanoTime();
        }
    }
}
