package btaoptimisations.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MeshBoundsTest {
    @Test
    void holdsSixNumbers() {
        long bounds = MeshBounds.of(-1, -100, 0, 100, 16, 7);
        assertTrue(MeshBounds.areKnown(bounds));
        assertEquals(-1, MeshBounds.lowX(bounds));
        assertEquals(-100, MeshBounds.lowY(bounds));
        assertEquals(0, MeshBounds.lowZ(bounds));
        assertEquals(100, MeshBounds.highX(bounds));
        assertEquals(16, MeshBounds.highY(bounds));
        assertEquals(7, MeshBounds.highZ(bounds));
    }

    @Test
    void farAwayGeometryHasNoBounds() {
        assertFalse(MeshBounds.areKnown(MeshBounds.of(0, 0, 0, 16, 101, 16)));
        assertFalse(MeshBounds.areWithinSection(MeshBounds.UNKNOWN));
    }

    @Test
    void knowsWhetherGeometryLeavesTheSection() {
        assertTrue(MeshBounds.areWithinSection(MeshBounds.of(0, 0, 0, 16, 16, 16)));
        assertFalse(MeshBounds.areWithinSection(MeshBounds.of(0, -1, 0, 16, 16, 16)));
        assertFalse(MeshBounds.areWithinSection(MeshBounds.of(0, 0, 0, 16, 16, 17)));
    }
}
