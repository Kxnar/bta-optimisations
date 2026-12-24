package dev.kxnar.bta.vulkan;

import dev.kxnar.bta.mesh.MeshBounds;
import java.util.ArrayList;
import java.util.List;

/**
 * Sections that were hidden in recent frames, in groups of up to eight that lie in a cube of two by two by two. Most of
 * them still are, and one test is enough to find that out for a whole group.
 */
final class HiddenGroups {
    /** Eight sections next to each other, or fewer, and the box around their geometry in blocks. */
    static final class Group {
        final int[] slots = new int[8];
        int count;
        int lowX, lowY, lowZ, highX, highY, highZ;
        private int key;

        private void add(int slot, int x, int y, int z, long bounds) {
            if (count == 0) {
                lowX = lowY = lowZ = Integer.MAX_VALUE;
                highX = highY = highZ = Integer.MIN_VALUE;
            }
            slots[count++] = slot;
            lowX = Math.min(lowX, x + MeshBounds.lowX(bounds));
            lowY = Math.min(lowY, y + MeshBounds.lowY(bounds));
            lowZ = Math.min(lowZ, z + MeshBounds.lowZ(bounds));
            highX = Math.max(highX, x + MeshBounds.highX(bounds));
            highY = Math.max(highY, y + MeshBounds.highY(bounds));
            highZ = Math.max(highZ, z + MeshBounds.highZ(bounds));
        }

        /** Whether a point is in the box or right next to it, so that nothing can be said about it from outside. */
        boolean isAround(double x, double y, double z) {
            return x > lowX - 1 && y > lowY - 1 && z > lowZ - 1 && x < highX + 1 && y < highY + 1 && z < highZ + 1;
        }
    }

    /** Sections in this many columns next to each other are never mistaken for others. */
    static final int WIDEST_VIEW = 128;

    private static final int SIDE = WIDEST_VIEW / 2;
    private final Group[] byPlace = new Group[SIDE * SIDE * 8];

    /** Only the first {@link #count} are in use. The others are kept for later frames. */
    private final List<Group> groups = new ArrayList<>();

    private int count;

    void clear() {
        for (int i = 0; i < count; i++) byPlace[groups.get(i).key] = null;
        count = 0;
    }

    int count() {
        return count;
    }

    Group get(int number) {
        return groups.get(number);
    }

    /**
     * @param x,y,z the corner of the section
     * @return false if this would need another group and there may not be one
     */
    boolean add(int slot, int x, int y, int z, long bounds, boolean mayBegin) {
        int key = (Math.floorMod(x >> 5, SIDE) * SIDE + Math.floorMod(z >> 5, SIDE)) * 8 + (y >> 5);
        var group = byPlace[key];
        if (group == null) {
            if (!mayBegin) return false;
            group = byPlace[key] = begin(key);
        }
        group.add(slot, x, y, z, bounds);
        return true;
    }

    private Group begin(int key) {
        if (count == groups.size()) groups.add(new Group());
        var group = groups.get(count++);
        group.key = key;
        group.count = 0;
        return group;
    }
}
