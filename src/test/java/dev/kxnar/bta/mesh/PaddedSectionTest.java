package dev.kxnar.bta.mesh;

import static dev.kxnar.bta.mesh.PaddedSection.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Meshes of whole cubes, against counting the faces that touch air. */
class PaddedSectionTest {
    /** Bytes of one face with its four corners as BTA has them, and packed. */
    private static final int FULL = 168, PACKED = 8;

    private static final int[] STEPS = {-Y, Y, -Z, Z, -1, 1};
    private static final Shape CUBE = cube();

    private final Output full = new Output();
    private final Packed packed = new Packed();

    private static Shape cube() {
        var corners = List.of(
                new Vertex(0, 0, 0, 0, 1),
                new Vertex(1, 0, 0, 1, 1),
                new Vertex(1, 1, 0, 1, 0),
                new Vertex(0, 1, 0, 0, 0));
        List<Face> faces = new ArrayList<>();
        for (int step : STEPS) {
            int left = Math.abs(step) == 1 ? Z : 1;
            int up = Math.abs(step) == Y ? Z : Y;
            faces.add(new Face(step, up, left, (byte) 0, (byte) 127, (byte) 0, corners));
        }
        return new Shape(true, faces);
    }

    /** In which only this kind of block exists. */
    private static Shape[] shapes() {
        var shapes = new Shape[256];
        shapes[255] = CUBE;
        return shapes;
    }

    private ByteBuffer unpacked() {
        ByteBuffer buffer = ByteBuffer.allocate(2097152);
        packed.write(buffer);
        return buffer.flip();
    }

    @Test
    void hasOneFaceForEachSideThatTouchesAir() {
        var random = new Random(313);
        for (int pass = 0; pass <= 64; pass++) {
            byte[] cells = new byte[SIZE], light = new byte[SIZE];
            random.nextBytes(light);
            for (int p = 0; p < cells.length; p++) if (random.nextInt(64) < pass) cells[p] = (byte) 255;
            int expected = 0;
            for (int y = 1; y <= 16; y++)
                for (int z = 1; z <= 16; z++)
                    for (int x = 1; x <= 16; x++) {
                        int p = Y * y + Z * z + x;
                        if (cells[p] != 0) for (int d : STEPS) if (cells[p + d] == 0) expected++;
                    }
            Shape[] shapes = shapes();
            var section = new PaddedSection(-16, 96, 16, (pass & 1) == 0, cells, light, shapes);
            // It must have copied all of these.
            Arrays.fill(cells, (byte) 0);
            Arrays.fill(light, (byte) 0);
            shapes[255] = null;
            assertTrue(section.mesh(0, 16, full));
            assertEquals(expected * FULL, full.size());
            assertTrue(section.pack(0, 16, packed));
            assertTrue(packed.storage() <= expected * PACKED);
            assertEquals(expected * FULL, packed.size());
            assertEquals(-1, unpacked().mismatch(full.view()));
        }
    }

    /** All blocks except for one layer of air, so that there are 512 faces. */
    private static byte[] layerOfAir() {
        var cells = new byte[SIZE];
        Arrays.fill(cells, (byte) 255);
        Arrays.fill(cells, 10 * Y, 11 * Y, (byte) 0);
        return cells;
    }

    @Test
    void evenlyLitRowsArePackedIntoOneFaceEach() {
        var lights = new byte[SIZE];
        Arrays.fill(lights, (byte) 0xeb);
        var section = new PaddedSection(496, 128, -1024, false, layerOfAir(), lights, shapes());
        assertTrue(section.pack(0, 16, packed));
        assertTrue(section.mesh(0, 16, full));
        assertEquals(32 * PACKED, packed.storage());
        assertEquals(512 * FULL, packed.size());
        assertEquals(-1, unpacked().mismatch(full.view()));
    }

    @Test
    void unevenLightInterruptsARow() {
        var lights = new byte[SIZE];
        Arrays.fill(lights, (byte) 0x80);
        for (int x = 1; x <= 16; x++) lights[10 * Y + Z + x] = (byte) x;
        var section = new PaddedSection(-512, 96, 1008, true, layerOfAir(), lights, shapes());
        assertTrue(section.pack(0, 16, packed));
        assertTrue(section.mesh(0, 16, full));
        assertTrue(packed.storage() > 32 * PACKED);
        assertEquals(-1, unpacked().mismatch(full.view()));
    }
}
