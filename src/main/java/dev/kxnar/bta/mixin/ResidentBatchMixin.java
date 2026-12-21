package dev.kxnar.bta.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.mesh.MeshBatch;
import dev.kxnar.bta.FrameStream;
import java.util.List;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.RenderGlobal;
import net.minecraft.client.render.camera.ICamera;
import net.minecraft.client.render.terrain.ChunkRenderer;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value=RenderGlobal.class,remap=false)
abstract class ResidentBatchMixin {
    @Shadow @Final private List<ChunkRenderer> dirtyChunks;
    @Shadow @Final private List<ChunkRenderer> nearChunks;
    @Shadow @Final private ChunkRenderer[] toAdd;
    @Unique private int opt$index;
    @Unique private boolean opt$far;

    @WrapMethod(method="updateDirtyChunks")
    private boolean opt$batch(ICamera camera,Operation<Boolean> original) {
        // Reapply the real selection pass only while the backlog is large.
        // Spare frame time can service many cheap empty or missing sections.
        boolean burst=FrameStream.BURST && dirtyChunks.size()>128 && dev.kxnar.bta.mesh.Backend.activeScene();
        long start=burst?System.nanoTime():0;
        for (int pass=1;;pass++) {
            opt$index=0;
            opt$far=false;
            boolean done;
            int before=dirtyChunks.size();
            try { done=original.call(camera); }
            finally { MeshBatch.owner().finish(); }
            if (!burst || done || pass>=12 || dirtyChunks.size()>=before || dirtyChunks.size()<=128
                    || System.nanoTime()-start>=FrameStream.REBUILD_NS) return done;
        }
    }

    @Inject(method="updateDirtyChunks",at=@At(value="INVOKE",ordinal=0,target=
            "Lnet/minecraft/client/render/terrain/ChunkRenderer;rebuild(Z)Z"),allow=1)
    private void opt$near(ICamera camera,CallbackInfoReturnable<Boolean> cir) {
        if (dev.kxnar.bta.mesh.Backend.activeScene()) MeshBatch.owner().near(nearChunks,opt$index++);
    }

    @Inject(method="updateDirtyChunks",at=@At(value="INVOKE",ordinal=1,target=
            "Lnet/minecraft/client/render/terrain/ChunkRenderer;rebuild(Z)Z"),allow=1)
    private void opt$far(ICamera camera,CallbackInfoReturnable<Boolean> cir) {
        if (opt$far || !dev.kxnar.bta.mesh.Backend.activeScene()) return;
        opt$far=true;
        MeshBatch.owner().far(toAdd,GameSettings.CHUNK_REBUILDS_PER_FRAME.value);
    }
}
