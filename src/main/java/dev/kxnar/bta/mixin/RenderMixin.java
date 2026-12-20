package dev.kxnar.bta.mixin;

import dev.kxnar.bta.DirtyList;
import java.util.List;
import net.minecraft.client.render.DirtyChunkRendererSorter;
import net.minecraft.client.render.camera.ICamera;
import net.minecraft.client.render.RenderGlobal;
import net.minecraft.client.render.terrain.ChunkRenderer;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=RenderGlobal.class, remap=false)
abstract class RenderMixin {
    @Shadow @Final @Mutable private List<ChunkRenderer> dirtyChunks;

    @Shadow @Final private List<ChunkRenderer> nearChunks;
    @Shadow @Final private ChunkRenderer[] toAdd;
    @Shadow @Final private DirtyChunkRendererSorter dirtyChunkRendererSorter;

    @Redirect(method="updateDirtyChunks", at=@At(value="INVOKE", target="Ljava/util/List;size()I", ordinal=0), allow=1)
    private int opt$select(List<ChunkRenderer> pending, ICamera camera) {
        if (pending instanceof DirtyList indexed && indexed.select(camera, dirtyChunkRendererSorter, nearChunks, toAdd))
            return 0;
        return pending.size();
    }

    @Inject(method="<init>", at=@At("RETURN"), allow=1)
    private void opt$index(CallbackInfo ci) {
        if (dirtyChunks.isEmpty() && dirtyChunks.getClass() == it.unimi.dsi.fastutil.objects.ObjectArrayList.class)
            dirtyChunks = new DirtyList();
    }
}
