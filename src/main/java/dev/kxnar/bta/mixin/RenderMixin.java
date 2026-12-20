package dev.kxnar.bta.mixin;

import dev.kxnar.bta.DirtyList;
import java.util.List;
import net.minecraft.client.render.RenderGlobal;
import net.minecraft.client.render.terrain.ChunkRenderer;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=RenderGlobal.class, remap=false)
abstract class RenderMixin {
    @Shadow @Final @Mutable private List<ChunkRenderer> dirtyChunks;

    @Inject(method="<init>", at=@At("RETURN"), allow=1)
    private void opt$index(CallbackInfo ci) {
        if (dirtyChunks.isEmpty() && dirtyChunks.getClass() == it.unimi.dsi.fastutil.objects.ObjectArrayList.class)
            dirtyChunks = new DirtyList();
    }
}
