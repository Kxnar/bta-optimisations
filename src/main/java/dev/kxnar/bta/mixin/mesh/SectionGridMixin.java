package dev.kxnar.bta.mixin.mesh;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import dev.kxnar.bta.mesh.MeshScheduler;
import dev.kxnar.bta.mesh.PendingSections;
import dev.kxnar.bta.mesh.SectionGrid;
import dev.kxnar.bta.startup.RendererChoice;
import java.util.List;
import net.minecraft.client.render.RenderGlobal;
import net.minecraft.client.render.camera.ICamera;
import net.minecraft.client.render.terrain.ChunkRenderer;
import net.minecraft.client.world.WorldClient;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** BTA's grid of sections around the camera. {@link MeshScheduler} decides which are built, and when. */
@Mixin(value = RenderGlobal.class, remap = false)
abstract class SectionGridMixin {
    @Shadow
    private ChunkRenderer[] chunkRenderers;

    @Shadow
    private WorldClient world;

    @Shadow
    private int xChunks, yChunks, zChunks;

    @Shadow
    @Final
    @Mutable
    private List<ChunkRenderer> dirtyChunks;

    @Unique
    private MeshScheduler opt$meshes;

    @Inject(method = "<init>", at = @At("RETURN"), allow = 1)
    private void opt$start(CallbackInfo ci) {
        opt$meshes = new MeshScheduler();
        dirtyChunks = new PendingSections(opt$meshes);
    }

    /**
     * Each time the camera has moved by eight blocks, BTA goes through all sections, although only the columns
     * at the edge have to move to the other side. This makes it skip a column that is in the right place, by
     * telling it that the column has no sections.
     */
    @ModifyExpressionValue(
            method = "resortChunks",
            at =
                    @At(
                            value = "FIELD",
                            ordinal = 0,
                            opcode = Opcodes.GETFIELD,
                            target = "Lnet/minecraft/client/render/RenderGlobal;yChunks:I"),
            allow = 1)
    private int opt$height(
            int height,
            @Local(index = 6) int x,
            @Local(index = 7) int xx,
            @Local(index = 9) int z,
            @Local(index = 10) int zz,
            @Local(index = 12) int y) {
        if (y != 0) {
            // With Vulkan only the lowest section moves now. The others follow when they have something to show.
            if (!RendererChoice.VULKAN) return height;
            opt$meshes.leaveBehind(z * xChunks + x);
            return 0;
        }
        var pos = ((SectionGrid.SectionRenderer) chunkRenderers[z * height * xChunks + x]).btaopt$position();
        return pos.x() == xx && pos.z() == zz ? 0 : height;
    }

    @Inject(method = "resortChunks", at = @At("HEAD"), allow = 1)
    private void opt$resorting(int x, int y, int z, CallbackInfo ci) {
        opt$meshes.setResorting(true);
    }

    @Inject(method = "resortChunks", at = @At("RETURN"), allow = 1)
    private void opt$moved(int x, int y, int z, CallbackInfo ci) {
        opt$meshes.setResorting(false);
    }

    @Inject(method = "allChanged", at = @At("RETURN"), allow = 2)
    private void opt$allChanged(CallbackInfo ci) {
        if (world != null && chunkRenderers != null && xChunks > 0 && yChunks > 0 && zChunks > 0)
            opt$meshes.setGrid(world, chunkRenderers, xChunks, yChunks, zChunks);
    }

    @Inject(method = "setDirty", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$dirty(int x0, int y0, int z0, int x1, int y1, int z1, CallbackInfo ci) {
        opt$meshes.blocksChanged(x0 >> 4, y0 >> 4, z0 >> 4, x1 >> 4, y1 >> 4, z1 >> 4);
        ci.cancel();
    }

    @Inject(method = "updateDirtyChunks", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$update(ICamera camera, CallbackInfoReturnable<Boolean> cir) {
        boolean done = opt$meshes.frame(camera, world, chunkRenderers, xChunks, yChunks, zChunks);
        cir.setReturnValue(done);
    }
}
