package dev.kxnar.bta.mixin.mesh;

import dev.kxnar.bta.mesh.BufferSpaceAllocator;
import dev.kxnar.bta.mesh.MeshPacket;
import dev.kxnar.bta.mesh.MeshPacketTarget;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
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
    private int opt$count;

    @Unique
    private ByteBuffer opt$staging;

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
        int size = packet.size;
        long at = opt$space.take(size);
        while (at + size >= capacity) expandVBO();
        opt$count++;
        if (opt$staging == null || opt$staging.capacity() < size)
            opt$staging = ByteBuffer.allocateDirect(Math.max(1 << 18, Integer.highestOneBit(size) * 2))
                    .order(ByteOrder.nativeOrder());
        opt$staging.clear().put(packet.data, 0, size).flip();
        GL41.glBindBuffer(GL41.GL_ARRAY_BUFFER, vbo);
        GL41.glBufferSubData(GL41.GL_ARRAY_BUFFER, at, opt$staging);
        GL41.glBindBuffer(GL41.GL_ARRAY_BUFFER, 0);
        return ((VertexBuffer) (Object) this).new Entry<>(opt$config, at, size);
    }

    @Inject(method = "removeEntry", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$remove(VertexBuffer.Entry<?> entry, CallbackInfo ci) {
        opt$space.free(entry.position, entry.size);
        opt$count--;
        ci.cancel();
    }

    @Inject(method = "entryCount", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$entries(CallbackInfoReturnable<Integer> cir) {
        cir.setReturnValue(opt$count);
    }
}
