package btaoptimisations.mixin.mesh;

import btaoptimisations.mesh.BufferSpaceAllocator;
import btaoptimisations.mesh.MeshPacket;
import btaoptimisations.mesh.MeshPacketTarget;
import net.minecraft.client.render.terrain.VertexBuffer;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import org.lwjgl.opengl.GL41;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The buffer with all terrain meshes, with OpenGL. To find free space for a mesh, BTA goes through the entries of
 * every section. {@link BufferSpaceAllocator} keeps track of it.
 */
@Mixin(value = VertexBuffer.class, remap = false)
abstract class TerrainBufferMixin implements MeshPacketTarget {
    @Unique
    private static final TessellatorTerrainImpl.TerrainVertexConfig opt$config =
            new TessellatorTerrainImpl.TerrainVertexConfig();

    /** The size of a vertex, where every mesh has to begin at a multiple of it. */
    @Unique
    private static final int opt$VERTEX_BYTES = 28;

    @Unique
    private final BufferSpaceAllocator opt$space = new BufferSpaceAllocator(opt$VERTEX_BYTES);

    @Unique
    private int opt$entryCount;

    @Shadow
    private int vbo;

    @Shadow
    private long capacity;

    @Shadow
    private void expandVBO() {
        throw new AssertionError();
    }

    @Override
    public VertexBuffer.Entry<?> btaopt$add(MeshPacket packet, boolean visible) {
        var data = packet.data();
        int size = data.remaining();
        long start = opt$space.take(size);
        while (start + size >= capacity) expandVBO();
        opt$entryCount++;
        GL41.glBindBuffer(GL41.GL_ARRAY_BUFFER, vbo);
        GL41.glBufferSubData(GL41.GL_ARRAY_BUFFER, start, data);
        GL41.glBindBuffer(GL41.GL_ARRAY_BUFFER, 0);
        return ((VertexBuffer) (Object) this).new Entry<>(opt$config, start, size);
    }

    @Inject(method = "removeEntry", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$remove(VertexBuffer.Entry<?> entry, CallbackInfo ci) {
        opt$space.free(entry.position, entry.size);
        opt$entryCount--;
        ci.cancel();
    }

    @Inject(method = "entryCount", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$entries(CallbackInfoReturnable<Integer> cir) {
        cir.setReturnValue(opt$entryCount);
    }
}
