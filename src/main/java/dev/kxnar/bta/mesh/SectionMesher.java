package dev.kxnar.bta.mesh;

import java.nio.ByteBuffer;
import java.util.BitSet;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkCache;
import net.minecraft.core.world.pos.TilePos;

/**
 * Builds the meshes of a section. Each thread has its own.
 *
 * <p>A worker reads the blocks and the light while the game may be changing them, without a lock. Every change marks the
 * section as outdated afterwards, so a mesh with half of a change in it is always followed by another one.
 */
public final class SectionMesher {
    /** In BTA's order. */
    private static final int SOLID = 0, TRANSLUCENT = 1;

    final SectionQuadBuilder quads = new SectionQuadBuilder();
    private final TessellatorTerrainImpl vertices = new TessellatorTerrainImpl(1 << 18);
    private final MeshPacketEncoder encoder = RendererChoice.DIRECT ? new MeshPacketEncoder() : null;

    /**
     * @param near the nine columns around the section, by z and then x
     * @param x,y,z the lowest block of the section
     * @param onWorker whether this is not the game thread. Then the result can be {@link SectionMesh#RETRY}.
     */
    public SectionMesh build(MeshScratch scratch, World world, Chunk[] near, int x, int y, int z, boolean onWorker) {
        boolean hasQuads = quads.load(near, x, y, z);
        if (quads.needsGameThread && onWorker) return SectionMesh.RETRY;
        long openings = quads.openings();
        if (!hasQuads) return SectionMesh.empty(quads.blockEntities(), openings);
        scratch.near = near;
        scratch.cx = x >> 4;
        scratch.cz = z >> 4;
        try {
            var reach =
                    new ChunkCache(world, new TilePos(x - 1, y - 1, z - 1), new TilePos(x + 17, y + 17, z + 17), false);
            quads.bind(reach);
            return new SectionMesh(
                    quads.hasPass(SOLID) ? build(SOLID, x, y, z) : null,
                    quads.hasPass(TRANSLUCENT) ? build(TRANSLUCENT, x, y, z) : null,
                    quads.blockEntities(),
                    openings);
        } finally {
            quads.bind(null);
            scratch.near = null;
        }
    }

    private MeshPacket build(int pass, int x, int y, int z) {
        vertices.drawing = false;
        vertices.startDrawingQuads();
        // As in ChunkRendererMultiDraw, positions are relative to a region of 512 by 512 blocks.
        vertices.setTranslation(-(x & ~511), 0, -(z & ~511));
        quads.render(pass, vertices);
        vertices.setTranslation(0, 0, 0);
        vertices.drawing = false;
        var made = vertices.data.getBuffer().flip();
        if (!made.hasRemaining()) return null;
        if (encoder == null) return copy(made);
        var packet = encoder.encode(made, x & 511, y, z & 511, pass == SOLID);
        if (RendererChoice.AUDIT) compare(packet, made);
        return packet;
    }

    /** For OpenGL, which draws BTA's vertices as they are. */
    private static MeshPacket copy(ByteBuffer vertices) {
        int size = vertices.remaining();
        var data = MeshPacketPool.take(size).put(0, vertices, vertices.position(), size);
        return new MeshPacket(data, size, size / MeshPacketEncoder.QUAD_BYTES, null, MeshBounds.UNKNOWN, false);
    }

    /** The mesh has to have exactly BTA's quads, each of them once, and in the same order unless it is sorted. */
    private static void compare(MeshPacket packet, ByteBuffer vertices) {
        int size = MeshPacketEncoder.QUAD_BYTES, count = vertices.remaining() / size;
        var decoded = MeshPacketEncoder.decode(packet);
        if (packet.quads != count) throw new AssertionError(packet.quads + " quads in the mesh of " + count);
        if (packet.starts == null) {
            if (vertices.mismatch(decoded) >= 0) throw new AssertionError("a mesh differs from its vertices");
            return;
        }
        var found = new BitSet(count);
        for (int quad = 0; quad < count; quad++) {
            var wanted = decoded.slice(quad * size, size);
            int candidate = found.nextClearBit(0);
            while (candidate < count && !vertices.slice(candidate * size, size).equals(wanted)) {
                candidate = found.nextClearBit(candidate + 1);
            }
            if (candidate == count) throw new AssertionError("a mesh has a quad that BTA has not made");
            found.set(candidate);
        }
    }
}
