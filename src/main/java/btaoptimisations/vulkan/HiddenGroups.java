package btaoptimisations.vulkan;

import btaoptimisations.mesh.MeshBounds;
import java.util.ArrayList;
import java.util.List;

/**
 * Sections that were hidden in recent frames, in groups of up to eight that lie in a cube of two by two by two. Most of
 * them still are, and one test is enough to find that out for a whole group.
 */
final class HiddenGroups {
    /** Up to eight sections, and the box around their geometry in blocks. */
    static final class Group {
        final int[] slots = new int[8];
        /** What it takes to draw them, so that nobody has to look it up again. */
        final int[] quads = new int[8], instances = new int[8];

        int count;
        int lowX, lowY, lowZ, highX, highY, highZ;
        private int place;

        private void clear() {
            count = 0;
            lowX = lowY = lowZ = Integer.MAX_VALUE;
            highX = highY = highZ = Integer.MIN_VALUE;
        }

        void add(int slot, int quads, int instance) {
            slots[count] = slot;
            this.quads[count] = quads;
            instances[count] = instance;
            count++;
        }

        /**
         * Extends the box.
         * @param x,y,z the corner of the section that the bounds belong to
         */
        void include(int x, int y, int z, long bounds) {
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

    /** In columns of sections. In a wider view, two groups could share a place in {@link #byPlace}. */
    static final int MAX_VIEW_WIDTH = 128;

    private static final int GROUP_SHIFT = 5;
    private static final int GROUPS_WIDE = MAX_VIEW_WIDTH / 2, GROUPS_HIGH = 256 >> GROUP_SHIFT;
    private final Group[] byPlace = new Group[GROUPS_WIDE * GROUPS_WIDE * GROUPS_HIGH];

    /** Only the first {@link #count} are in use. The others are kept for later frames. */
    private final List<Group> groups = new ArrayList<>();

    private int count;

    void clear() {
        for (int i = 0; i < count; i++) byPlace[groups.get(i).place] = null;
        count = 0;
    }

    int count() {
        return count;
    }

    Group get(int number) {
        return groups.get(number);
    }

    /**
     * The group for a section with this corner.
     * @return null if it would be a new one and there may not be another
     */
    Group at(int x, int y, int z, boolean mayStartGroup) {
        int groupX = Math.floorMod(x >> GROUP_SHIFT, GROUPS_WIDE),
                groupZ = Math.floorMod(z >> GROUP_SHIFT, GROUPS_WIDE);
        int place = (groupX * GROUPS_WIDE + groupZ) * GROUPS_HIGH + (y >> GROUP_SHIFT);
        var group = byPlace[place];
        if (group == null && mayStartGroup) group = byPlace[place] = startGroup(place);
        return group;
    }

    private Group startGroup(int place) {
        if (count == groups.size()) groups.add(new Group());
        var group = groups.get(count++);
        group.place = place;
        group.clear();
        return group;
    }
}
