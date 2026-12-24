package dev.kxnar.bta.mesh;

import net.minecraft.client.render.terrain.VertexBuffer;

/** Something that draws a finished mesh with OpenGL: BTA's RenderList, and the VertexBuffer it keeps its vertices in. */
public interface MeshPacketTarget {
    /** @param visible whether to draw it from now on. If not, it is only uploaded. */
    VertexBuffer.Entry<?> btaopt$add(MeshPacket packet, boolean visible);
}
