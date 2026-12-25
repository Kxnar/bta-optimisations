package dev.kxnar.bta.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.kxnar.bta.mesh.MeshBounds;
import org.junit.jupiter.api.Test;

class HiddenGroupsTest {
    /** Everything is relative to this section, which begins a group. */
    private static final int X = -64, Y = 32, Z = 96;

    private static final long FULL = MeshBounds.of(0, 0, 0, 16, 16, 16);

    private final HiddenGroups groups = new HiddenGroups();

    @Test
    void eightNeighboursShareOneBox() {
        for (int i = 0; i < 8; i++) {
            assertTrue(groups.add(i, X + (i & 1) * 16, Y + (i >> 1 & 1) * 16, Z + (i >> 2) * 16, FULL, i == 0));
        }
        assertEquals(1, groups.count());
        var group = groups.get(0);
        assertEquals(8, group.count);
        assertEquals(X, group.lowX);
        assertEquals(X + 32, group.highX);
        assertEquals(Y + 32, group.highY);
        assertEquals(Z + 32, group.highZ);
        assertTrue(group.isAround(X + 32.5, Y, Z));
        assertFalse(group.isAround(X + 33.5, Y, Z));
    }

    @Test
    void theNextSectionNeedsAnotherGroup() {
        assertTrue(groups.add(0, X, Y, Z, FULL, true));
        assertFalse(groups.add(1, X + 32, Y, Z, FULL, false));
        assertTrue(groups.add(1, X + 32, Y, Z, FULL, true));
        assertEquals(2, groups.count());
    }

    @Test
    void startsAgain() {
        assertTrue(groups.add(0, X, Y, Z, FULL, true));
        groups.clear();
        assertEquals(0, groups.count());
        assertFalse(groups.add(0, X, Y, Z, FULL, false));
        assertTrue(groups.add(5, X, Y, Z, FULL, true));
        assertEquals(1, groups.get(0).count);
        assertEquals(5, groups.get(0).slots[0]);
    }
}
