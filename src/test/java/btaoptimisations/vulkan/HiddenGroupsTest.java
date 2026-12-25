package btaoptimisations.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import btaoptimisations.mesh.MeshBounds;
import org.junit.jupiter.api.Test;

class HiddenGroupsTest {
    /** Everything is relative to this section, which begins a group. */
    private static final int X = -64, Y = 32, Z = 96;

    private static final long FULL = MeshBounds.of(0, 0, 0, 16, 16, 16);

    private final HiddenGroups groups = new HiddenGroups();

    private boolean add(int slot, int x, int y, int z, boolean mayStartGroup) {
        var group = groups.at(x, y, z, mayStartGroup);
        if (group == null) return false;
        group.add(slot, 100 + slot, 200 + slot);
        group.include(x, y, z, FULL);
        return true;
    }

    @Test
    void eightNeighboursShareOneBox() {
        for (int i = 0; i < 8; i++) {
            assertTrue(add(i, X + (i & 1) * 16, Y + (i >> 1 & 1) * 16, Z + (i >> 2) * 16, i == 0));
        }
        assertEquals(1, groups.count());
        var group = groups.get(0);
        assertEquals(8, group.count);
        assertEquals(107, group.quads[7]);
        assertEquals(207, group.instances[7]);
        assertEquals(X, group.lowX);
        assertEquals(X + 32, group.highX);
        assertEquals(Y + 32, group.highY);
        assertEquals(Z + 32, group.highZ);
        assertTrue(group.isAround(X + 32.5, Y, Z));
        assertFalse(group.isAround(X + 33.5, Y, Z));
    }

    @Test
    void theNextSectionNeedsAnotherGroup() {
        assertTrue(add(0, X, Y, Z, true));
        assertFalse(add(1, X + 32, Y, Z, false));
        assertTrue(add(1, X + 32, Y, Z, true));
        assertEquals(2, groups.count());
    }

    @Test
    void startsAgain() {
        assertTrue(add(0, X, Y, Z, true));
        groups.clear();
        assertEquals(0, groups.count());
        assertFalse(add(0, X, Y, Z, false));
        assertTrue(add(5, X, Y, Z, true));
        assertEquals(1, groups.get(0).count);
        assertEquals(5, groups.get(0).slots[0]);
    }
}
