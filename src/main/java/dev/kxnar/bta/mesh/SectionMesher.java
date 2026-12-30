package dev.kxnar.bta.mesh;

import dev.kxnar.bta.startup.Audit;
import dev.kxnar.bta.startup.RendererChoice;
import java.nio.ByteBuffer;
import java.util.BitSet;
import net.minecraft.client.render.block.model.generic.BlockModelGeneric;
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
    /** BTA's two passes. */
    private static final int SOLID = 0, TRANSLUCENT = 1;

    private final SectionCells cells = new SectionCells();
    private final TessellatorTerrainImpl vertices = new TessellatorTerrainImpl(1 << 18);
    final BoxDrawer boxes = new BoxDrawer(cells, vertices);
    private final TilePos position = new TilePos();
    private final MeshPacketEncoder encoder = RendererChoice.VULKAN ? new MeshPacketEncoder() : null;

    /**
     * @param neighbours the nine columns around the section, by z and then x
     * @param x,y,z the lowest block of the section
     * @param onWorker whether this is not the game thread. Then the result can be {@link SectionMesh#RETRY}.
     */
    public SectionMesh build(
            MeshScratch scratch, World world, Chunk[] neighbours, int x, int y, int z, boolean onWorker) {
        cells.survey(neighbours[4].getSection(y >> 4));
        if (cells.needsGameThread() && onWorker) return SectionMesh.RETRY;
        var blockEntities = cells.blockEntities();
        long openings = cells.openings();
        if (cells.isEmpty()) return SectionMesh.empty(blockEntities, openings);

        scratch.begin(neighbours, x >> 4, z >> 4);
        try {
            var reach =
                    new ChunkCache(world, new TilePos(x - 1, y - 1, z - 1), new TilePos(x + 17, y + 17, z + 17), false);
            cells.load(neighbours, reach, x, y, z);
            // As in ChunkRendererMultiDraw, positions are relative to a region of 512 by 512 blocks. & ~511 rounds down
            // to a multiple of 512, and & 511 is the rest. Both also work for negative numbers.
            int regionX = x & ~511, regionZ = z & ~511;
            vertices.setTranslation(-regionX, 0, -regionZ);
            boxes.start(reach, -regionX, -regionZ);
            return new SectionMesh(
                    cells.hasPass(SOLID) ? build(SOLID, reach) : null,
                    cells.hasPass(TRANSLUCENT) ? build(TRANSLUCENT, reach) : null,
                    blockEntities,
                    openings);
        } finally {
            boxes.stop();
            scratch.end();
        }
    }

    private MeshPacket build(int pass, ChunkCache world) {
        vertices.drawing = false;
        vertices.startDrawingQuads();
        drawBlocks(pass, world);
        vertices.drawing = false;
        var made = vertices.data.getBuffer().flip();
        if (!made.hasRemaining()) return null;
        if (encoder == null) return copy(made);
        var packet = encoder.encode(made, cells.x & 511, cells.y, cells.z & 511, pass == SOLID);
        if (Audit.ON) compare(packet, made);
        return packet;
    }

    /** One pass of {@code ChunkRendererMultiDraw.rebuild}, in the same order. */
    private void drawBlocks(int pass, ChunkCache world) {
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int cell = cells.cell(cells.x + x, cells.y + y, cells.z + z);
                    var block = cells.facts[cells.ids[cell]];
                    if (block.pass != pass) continue;
                    boolean isHidden = cells.isBuried(cell) || cells.isInsideFluid(cell);
                    if (isHidden && !Audit.ON) continue;
                    int before = vertices.data.vertexCount;
                    vertices.setLightmapCoord2i(15, 15);
                    vertices.setColor4i(255, 255, 255, 255);
                    vertices.setTextureUV(0.0, 0.0);
                    vertices.setShade1i(255);
                    position.set(cells.x + x, cells.y + y, cells.z + z);
                    if (block.plainBoxes != null && cells.hasKnownNeighbours(cell)) {
                        // Going through renderAttached would look up the block data and allocate a wrapper per block.
                        var source = (BlockModelGeneric<?>) block.model;
                        if (Audit.ON)
                            boxes.drawAndCompare(
                                    source,
                                    block.plainBoxes,
                                    position,
                                    0,
                                    0,
                                    0,
                                    true,
                                    () -> source.render(vertices, world, position));
                        else boxes.draw(source, block.plainBoxes, position, 0, 0, 0, true);
                    } else block.model.render(vertices, world, position);
                    if (isHidden && vertices.data.vertexCount != before)
                        throw new AssertionError("a hidden block was drawn at " + position);
                }
            }
        }
    }

    /** For OpenGL, which draws BTA's vertices as they are. */
    private static MeshPacket copy(ByteBuffer vertices) {
        int size = vertices.remaining();
        var data = MeshPacketPool.take(size).put(0, vertices, vertices.position(), size);
        return new MeshPacket(data, size, size / MeshPacketEncoder.QUAD_BYTES, null, MeshBounds.UNKNOWN, false);
    }

    /** Fails unless the mesh has exactly BTA's quads, in the same order unless it is sorted. */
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
