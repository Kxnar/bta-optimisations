package dev.kxnar.bta.mixin;

import dev.kxnar.bta.DrawEntries;
import dev.kxnar.bta.mesh.*;
import java.util.*;
import net.minecraft.client.render.terrain.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = RenderList.class, remap = false)
abstract class DrawMixin implements PacketList {
    @Shadow
    @Final
    private VertexBuffer vertexBuffer;

    @Shadow
    @Mutable
    @Final
    private List<VertexBuffer.Entry<?>> entryList;

    @Shadow
    @Final
    private Set<VertexBuffer.Entry<?>> visibleEntries;

    @Shadow
    private boolean visibleEntriesUpdated;

    @Inject(method = "<init>", at = @At("RETURN"), allow = 1)
    private void opt$entries(CallbackInfo ci) {
        entryList = new DrawEntries<>();
    }

    @Override
    public VertexBuffer.Entry<?> btaopt$add(Packet packet, boolean visible) {
        var entry = ((PacketList) vertexBuffer).btaopt$add(packet, visible);
        entryList.add(entry);
        if (visible) {
            visibleEntries.add(entry);
            visibleEntriesUpdated = true;
        }
        return entry;
    }
}
