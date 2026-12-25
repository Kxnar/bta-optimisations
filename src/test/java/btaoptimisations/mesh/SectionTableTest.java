package btaoptimisations.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** What goes into a row has to come out of it, and rows must not touch each other. */
class SectionTableTest {
    private static final int SLOTS = 50;

    @Test
    void givesBackWhatItWasGiven() {
        var random = new Random(41);
        var table = new SectionTable(SLOTS);
        var packets = new MeshPacket[SLOTS];
        for (int slot : random.ints(0, SLOTS).distinct().limit(SLOTS).toArray()) {
            packets[slot] = packet(random);
            table.setPosition(slot, slot * -16, slot, slot * 160);
            table.setSolid(slot, slot * 1000, packets[slot]);
        }
        for (int slot = 0; slot < SLOTS; slot++) {
            var packet = packets[slot];
            assertEquals(slot * -16, table.x(slot));
            assertEquals(slot, table.y(slot));
            assertEquals(slot * 160, table.z(slot));
            assertEquals(slot * 1000, table.address(slot));
            assertEquals(packet.bounds, table.bounds(slot));
            assertEquals(packet.quads, table.quads(slot));
            assertTrue(table.isSorted(slot));
            for (int run = 0; run <= MeshPacket.RUNS; run++) assertEquals(packet.starts[run], table.start(slot, run));
            for (int run = 0; run < MeshPacket.RUNS; run++) {
                boolean isEmpty = packet.starts[run] == packet.starts[run + 1];
                assertEquals(isEmpty, (table.emptyRuns(slot) >> run & 1) != 0);
            }
        }
    }

    @Test
    void largeOrUnsortedSectionsHaveNoRuns() {
        var table = new SectionTable(2);
        int[] starts = new int[MeshPacket.RUNS + 1];
        starts[MeshPacket.RUNS] = 70_000;
        table.setSolid(0, 0, new MeshPacket(null, 0, 70_000, starts, MeshBounds.UNKNOWN, false));
        table.setSolid(1, 0, new MeshPacket(null, 0, 10, null, MeshBounds.UNKNOWN, false));
        assertFalse(table.isSorted(0));
        assertFalse(table.isSorted(1));
        assertEquals(70_000, table.quads(0));
    }

    private static MeshPacket packet(Random random) {
        int[] starts = new int[MeshPacket.RUNS + 1];
        for (int run = 0; run < MeshPacket.RUNS; run++) {
            starts[run + 1] = starts[run] + (random.nextBoolean() ? random.nextInt(4000) : 0);
        }
        long bounds = MeshBounds.of(-3, 0, 1, 16, 9, 12);
        return new MeshPacket(null, 0, starts[MeshPacket.RUNS], starts, bounds, false);
    }
}
