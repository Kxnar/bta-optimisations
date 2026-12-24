package dev.kxnar.bta.mesh;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.BitSet;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkCache;
import net.minecraft.core.world.pos.TilePos;

/**
 * Builds one section into upload-ready packets. A worker reads the live block and
 * light arrays without a lock. Every change to them marks the section dirty again
 * afterwards, so a build that raced with an edit is always followed by another.
 */
public final class SectionMesher {
    final SectionQuadBuilder emitter = new SectionQuadBuilder();
    private final TessellatorTerrainImpl out = new TessellatorTerrainImpl(1 << 18);
    private final CubeQuadBuffer lane = new CubeQuadBuffer();
    private final TilePos min = new TilePos(), max = new TilePos();
    private final MeshPacketEncoder encoder = RendererChoice.DIRECT ? new MeshPacketEncoder() : null;

    public SectionMesh build(MeshScratch scratch, World world, Chunk[] near, int x, int y, int z, boolean worker) {
        boolean draws = emitter.load(near, x, y, z);
        if (emitter.foreign && worker) return SectionMesh.RETRY;
        long openings = emitter.openings();
        if (!draws) return SectionMesh.empty(emitter.tiles(), openings);
        PaddedSection whole = emitter.section();
        if (whole != null) {
            lane.whole(whole);
            return lane.size() == 0
                    ? SectionMesh.empty(null, openings)
                    : new SectionMesh(cubes(x, y, z), null, null, openings);
        }
        scratch.near = near;
        scratch.cx = x >> 4;
        scratch.cz = z >> 4;
        try {
            var cache = new ChunkCache(world, min.set(x - 1, y - 1, z - 1), max.set(x + 17, y + 17, z + 17), false);
            emitter.bind(cache);
            return new SectionMesh(
                    (emitter.passes & 1) != 0 ? pass(0, x, y, z) : null,
                    (emitter.passes & 2) != 0 ? pass(1, x, y, z) : null,
                    emitter.tiles(),
                    openings);
        } finally {
            emitter.bind(null);
            scratch.near = null;
        }
    }

    private MeshPacket cubes(int x, int y, int z) {
        int size = lane.size();
        if (encoder != null) {
            var store = VisibleSections.MAIN.store();
            // When greedy meshing is active, route cubes through vertices() so 2D merging collapses flat faces.
            MeshPacket packet = (store == null || !store.greedy())
                            && size / 168 > 8 * lane.section().shapes().length
                    ? encoder.cubes(lane)
                    : null;
            if (packet != null) {
                if (RendererChoice.AUDIT) audit(packet, expand(size));
                return packet;
            }
            return finish(expand(size), 0, x, y, z);
        }
        byte[] data = new byte[size];
        lane.write(ByteBuffer.wrap(data).order(ByteOrder.nativeOrder()));
        return new MeshPacket(data, size, size / 168, 0, null, null, true, false);
    }

    private ByteBuffer expand(int size) {
        out.data.resizeIfNeeded(size);
        ByteBuffer vertices = out.data.getBuffer().clear();
        lane.write(vertices);
        return vertices.flip();
    }

    private MeshPacket pass(int pass, int x, int y, int z) {
        out.drawing = false;
        out.startDrawingQuads();
        // Coordinates are relative to a 512-block region, as in ChunkRendererMultiDraw.
        out.setTranslation(-((x >> 9) << 9), 0, -((z >> 9) << 9));
        emitter.render(pass, out);
        out.setTranslation(0, 0, 0);
        out.drawing = false;
        ByteBuffer vertices = out.data.getBuffer().flip();
        return vertices.hasRemaining() ? finish(vertices, pass, x, y, z) : null;
    }

    private MeshPacket finish(ByteBuffer vertices, int pass, int x, int y, int z) {
        int size = vertices.remaining();
        if (encoder != null) {
            MeshPacket packet = encoder.vertices(vertices, x & 511, y, z & 511, pass == 0);
            if (RendererChoice.AUDIT) audit(packet, vertices);
            return packet;
        }
        byte[] data = new byte[size];
        vertices.get(0, data);
        return new MeshPacket(data, size, size / 168, 0, null, null, true, false);
    }

    /** The packet has to hold exactly BTA's quads, each of them once. */
    private static void audit(MeshPacket packet, ByteBuffer vertices) {
        int rawQuads = vertices.remaining() / 168;
        var made = ByteBuffer.allocate(rawQuads * 168).order(ByteOrder.nativeOrder());
        MeshPacketEncoder.restore(packet, made);
        if (made.position() != rawQuads * 168)
            throw new AssertionError("terrain packet size " + made.position() + " vs " + rawQuads * 168);
        var used = new BitSet();
        for (int q = 0; q < rawQuads; q++) {
            int scan = packet.starts == null && packet.quads == rawQuads ? q : 0;
            while (scan < rawQuads
                    && (used.get(scan) || !vertices.slice(scan * 168, 168).equals(made.slice(q * 168, 168)))) scan++;
            if (scan == rawQuads || packet.starts == null && packet.quads == rawQuads && scan != q)
                throw new AssertionError("terrain packet differs at " + q);
            used.set(scan);
        }
    }
}
