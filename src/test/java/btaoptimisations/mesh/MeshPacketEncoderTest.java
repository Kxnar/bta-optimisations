package btaoptimisations.mesh;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** A mesh has to have the same quads as BTA's vertices, bit by bit. */
class MeshPacketEncoderTest {
    private static final int SIZE = MeshPacketEncoder.QUAD_BYTES;
    private static final int X = 496, Y = 64, Z = 16;

    private final Random random = new Random(8);
    private final MeshPacketEncoder encoder = new MeshPacketEncoder();
    private final ByteBuffer vertices = ByteBuffer.allocate(5000 * SIZE).order(ByteOrder.LITTLE_ENDIAN);

    @Test
    void translucentQuadsKeepTheirOrder() {
        for (int i = 0; i < 3000; i++) addRandomQuad();
        var packet = encode(false);
        assertEquals(3000, packet.quads);
        assertNull(packet.starts);
        assertEquals(-1, vertices.mismatch(MeshPacketEncoder.decode(packet)));
    }

    @Test
    void solidQuadsAreTheSameInAnotherOrder() {
        for (int i = 0; i < 3000; i++) addRandomQuad();
        var packet = encode(true);
        assertEquals(sorted(vertices), sorted(MeshPacketEncoder.decode(packet)));
        assertEquals(3000, packet.starts[MeshPacket.RUNS]);
    }

    private static List<ByteBuffer> sorted(ByteBuffer quads) {
        var list = new ArrayList<ByteBuffer>();
        for (int at = 0; at < quads.limit(); at += SIZE) list.add(quads.slice(at, SIZE));
        Collections.sort(list);
        return list;
    }

    @Test
    void outermostTopsComeFirst() {
        for (int height : new int[] {3, 9, 5}) addTop(1, height, 1);
        var decoded = MeshPacketEncoder.decode(encode(true)).order(ByteOrder.LITTLE_ENDIAN);
        float[] heights = new float[3];
        for (int quad = 0; quad < 3; quad++) heights[quad] = decoded.getFloat(quad * SIZE + 4) - Y;
        assertArrayEquals(new float[] {9, 5, 3}, heights);
    }

    @Test
    void lakesAreFlat() {
        addTop(0, 5, 0);
        addTop(15, 5, 15);
        assertTrue(encode(false).flat);
        addTop(15, 5, 15);
        assertFalse(encode(false).flat, "two quads in the same place");
    }

    @Test
    void differentHeightsAreNotFlat() {
        addTop(0, 5, 0);
        addTop(1, 6, 0);
        assertFalse(encode(false).flat);
    }

    @Test
    void boundsAreAroundAllQuads() {
        addTop(2, 5, 3);
        addTop(9, 7, 12);
        long bounds = encode(true).bounds;
        assertEquals(MeshBounds.of(2, 5, 3, 10, 7, 13), bounds);
    }

    private MeshPacket encode(boolean sorts) {
        int count = vertices.position();
        vertices.flip();
        var packet = encoder.encode(vertices, X, Y, Z, sorts);
        vertices.limit(count);
        // So that a test can add more.
        if (count < vertices.capacity()) vertices.position(0);
        added = count;
        return packet;
    }

    private int added;

    private void addTop(int x, int y, int z) {
        addQuad(X + x, Y + y, Z + z, 1, 0xffffff, 0.25f);
    }

    private void addRandomQuad() {
        // Many are equal except for their place, as in the game.
        float x = X + random.nextInt(16), y = Y + random.nextInt(16), z = Z + random.nextInt(16);
        if (random.nextInt(4) == 0) x += random.nextFloat() - 0.5f;
        int colour = random.nextInt(4) == 0 ? random.nextInt(1 << 24) : 0xffffff;
        addQuad(x, y, z, random.nextInt(1, 3), colour, random.nextInt(8) / 8f);
    }

    /** The top of a block, facing up. */
    private void addQuad(float x, float y, float z, float width, int colour, float u) {
        if (vertices.position() == 0 && added > 0)
            vertices.limit(vertices.capacity()).position(added);
        float[][] corners = {{x, z}, {x, z + 1}, {x + width, z + 1}, {x + width, z}};
        int[] lights = random.ints(4).toArray();
        for (int corner : new int[] {0, 1, 2, 0, 2, 3}) {
            vertices.putFloat(corners[corner][0]).putFloat(y).putFloat(corners[corner][1]);
            vertices.putShort((short) colour).put((byte) (colour >> 16));
            vertices.put((byte) 0).put((byte) 127).put((byte) 0);
            vertices.putFloat(u + corner / 100f).putFloat(u);
            vertices.putShort((short) lights[corner]);
        }
    }
}
