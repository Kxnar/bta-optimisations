package dev.kxnar.bta.mesh;

import net.minecraft.client.render.terrain.VertexBuffer;

/** RenderList and VertexBuffer take finished packets through this. */
public interface MeshPacketTarget {
    VertexBuffer.Entry<?> btaopt$add(MeshPacket packet, boolean visible);
}
