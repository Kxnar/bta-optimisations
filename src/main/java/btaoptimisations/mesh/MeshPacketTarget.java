package btaoptimisations.mesh;

import net.minecraft.client.render.terrain.VertexBuffer;

/** What our mixins add to BTA's RenderList and VertexBuffer, which draw the meshes with OpenGL. */
public interface MeshPacketTarget {
    /** @param visible whether to draw it from now on. If not, it is only uploaded. */
    VertexBuffer.Entry<?> btaopt$add(MeshPacket packet, boolean visible);
}
