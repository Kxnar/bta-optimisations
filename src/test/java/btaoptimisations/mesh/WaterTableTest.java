package btaoptimisations.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** What goes into a row has to come out of it, and rows must not touch each other. */
class WaterTableTest {
    private static final int SLOTS = 50;

    @Test
    void givesBackWhatItWasGiven() {
        var table = new WaterTable(SLOTS);
        for (int slot = SLOTS - 1; slot >= 0; slot--) {
            table.set(slot, slot * -16, slot, slot * 160, slot * 1000, packet(slot));
        }
        for (int slot = 0; slot < SLOTS; slot++) {
            assertEquals(slot * -16, table.x(slot));
            assertEquals(slot, table.y(slot));
            assertEquals(slot * 160, table.z(slot));
            assertEquals(slot * 1000, table.address(slot));
            assertEquals(packet(slot).bounds, table.bounds(slot));
            assertEquals(slot * 7, table.quads(slot));
            assertEquals(slot % 3 == 0, table.isFlat(slot));
        }
    }

    private static MeshPacket packet(int slot) {
        return new MeshPacket(null, 0, slot * 7, null, MeshBounds.of(-3, 0, 1, 16, slot, 12), slot % 3 == 0);
    }
}
