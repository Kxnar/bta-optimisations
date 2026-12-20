package dev.kxnar.bta.mixin;

import dev.kxnar.bta.DrawEntries;
import java.util.*;
import net.minecraft.client.render.terrain.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=RenderList.class, remap=false)
abstract class DrawMixin {
    @Shadow @Final private VertexBuffer vertexBuffer;
    @Shadow @Mutable @Final private List<VertexBuffer.Entry<?>> entryList;

    @Inject(method="<init>", at=@At("RETURN"), allow=1)
    private void opt$entries(CallbackInfo ci) {
        if (vertexBuffer.getClass() == VertexBuffer.class && entryList.getClass() == ArrayList.class
                && entryList.isEmpty()) entryList = new DrawEntries<>();
    }
}
