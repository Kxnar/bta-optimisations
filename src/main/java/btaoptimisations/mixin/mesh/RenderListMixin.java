package btaoptimisations.mixin.mesh;

import btaoptimisations.mesh.DrawEntries;
import btaoptimisations.mesh.MeshPacket;
import btaoptimisations.mesh.MeshPacketTarget;
import java.util.List;
import java.util.Set;
import net.minecraft.client.render.terrain.RenderList;
import net.minecraft.client.render.terrain.VertexBuffer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The sections that BTA draws together, with OpenGL. Accepts the meshes we have built. */
@Mixin(value = RenderList.class, remap = false)
abstract class RenderListMixin implements MeshPacketTarget {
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
    public VertexBuffer.Entry<?> btaopt$add(MeshPacket packet, boolean visible) {
        var entry = ((MeshPacketTarget) vertexBuffer).btaopt$add(packet, visible);
        entryList.add(entry);
        if (visible) {
            visibleEntries.add(entry);
            visibleEntriesUpdated = true;
        }
        return entry;
    }
}
