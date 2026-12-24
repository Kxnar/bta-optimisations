package dev.kxnar.bta.mesh;

import java.util.Arrays;

/**
 * Finds the sections that can be seen, the nearest ones first.
 *
 * <p>A line of sight begins in the section with the camera and goes on from section to section. It never turns back: if
 * it has gone to the east, it does not go to the west any more. So the search starts at the camera and takes only steps
 * that lead away from it. It can enter a section through the side that faces the camera along each axis, and leave through
 * the opposite one, provided that {@link SectionOpenings} connects the two.
 *
 * <p>There are thousands of sections in view and this runs in every frame. So the search takes whole columns: a number
 * has one bit for each of the column's layers, and one operation answers a question for all of them. Columns are visited
 * by their distance from the camera, so that all ways into a column are known when its turn comes. Within a column, a line
 * of sight only goes up from the layer of the camera, or only down.
 *
 * <p>Layer 0 is the open space below the world, layer 1 the lowest section, and the last one the open space above.
 */
final class SectionSearch {
    /** Sides have the numbers of BTA's. */
    private static final int WEST = 0, EAST = 1, BOTTOM = 2, TOP = 3, NORTH = 4, SOUTH = 5, SIDES = 6;

    private final int sizeX, sizeY, sizeZ, layers;
    private final FrustumColumns frustum;

    /**
     * What is known about the sections in a column. For each pair of sides, which sections one can see through from the
     * first to the second. Behind those, which sections have anything to draw, solid quads, and water. One bit for each
     * section in every number.
     */
    private final char[] contents;

    private static final int ANYTHING = SIDES * SIDES, SOLID = ANYTHING + 1, WATER = ANYTHING + 2;
    /** Numbers per column. */
    private static final int NUMBERS = 40;

    /** For each column of the grid, by z and then x, the slot of its lowest section, and where its {@link #contents} are. */
    private final int[] lowestSlots, contentsAt;

    /** For each column three sets of layers: entered from the west or east, entered from the north or south, and seen. */
    private final int[] reached;

    private static final int THROUGH_X = 0, THROUGH_Z = 1, SEEN = 2, SETS = 3;
    private int firstX, firstZ;

    /** The results. Sections with both solid quads and water are in both lists. */
    final SlotList all = new SlotList(), solid = new SlotList(), water = new SlotList();

    // The search at hand.

    /** Layers that let everything through, whatever they contain. */
    private int open;

    private int cameraLayer;

    SectionSearch(int sizeX, int sizeY, int sizeZ) {
        if (sizeY > Character.SIZE)
            throw new IllegalArgumentException("a world with " + sizeY + " sections per column");
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        layers = sizeY + 2;
        frustum = new FrustumColumns(sizeX, sizeZ, layers);
        int columns = sizeX * sizeZ;
        contents = new char[columns * NUMBERS];
        for (int slot = 0; slot < columns * sizeY; slot++) describe(slot, SectionOpenings.ALL, false, false);
        lowestSlots = new int[columns];
        contentsAt = new int[columns];
        reached = new int[columns * SETS];
        for (var list : new SlotList[] {all, solid, water}) list.setCapacity(columns * sizeY);
    }

    /** Which columns of the world the grid covers. Each of them has a fixed place in it, whatever the camera does. */
    void place(int firstX, int firstZ) {
        this.firstX = firstX;
        this.firstZ = firstZ;
        for (int z = 0; z < sizeZ; z++) {
            for (int x = 0; x < sizeX; x++) {
                int gridX = Math.floorMod(firstX + x, sizeX), gridZ = Math.floorMod(firstZ + z, sizeZ);
                lowestSlots[z * sizeX + x] = gridZ * sizeY * sizeX + gridX;
                contentsAt[z * sizeX + x] = (gridZ * sizeX + gridX) * NUMBERS;
            }
        }
    }

    /** Takes note of a new mesh. */
    void describe(int slot, long openings, boolean hasSolid, boolean hasWater) {
        int row = slot / sizeX, column = row / sizeY * sizeX + slot % sizeX;
        int at = column * NUMBERS, bit = 1 << row % sizeY;
        for (int pair = 0; pair < SIDES * SIDES; pair++) set(at + pair, bit, (openings >>> pair & 1) != 0);
        set(at + ANYTHING, bit, hasSolid || hasWater);
        set(at + SOLID, bit, hasSolid);
        set(at + WATER, bit, hasWater);
    }

    private void set(int at, int bit, boolean on) {
        contents[at] = (char) (on ? contents[at] | bit : contents[at] & ~bit);
    }

    FrustumColumns frustum() {
        return frustum;
    }

    /** Whether these are the coordinates of a column in the grid. */
    boolean isInside(int columnX, int columnZ) {
        return columnX >= firstX && columnX < firstX + sizeX && columnZ >= firstZ && columnZ < firstZ + sizeZ;
    }

    private void begin() {
        all.count = solid.count = water.count = 0;
        Arrays.fill(reached, 0);
    }

    // ---- From the camera outwards.

    /**
     * Looks from a section inside the grid. {@link #frustum} has to be up to date.
     *
     * @param cameraX,cameraY,cameraZ the section with the camera
     * @param wallsHide whether to go only where {@link SectionOpenings} connects sides. The nearest come first either
     *     way.
     */
    void findFrom(int cameraX, int cameraY, int cameraZ, boolean wallsHide) {
        begin();
        cameraLayer = Math.max(0, Math.min(layers - 1, cameraY + 1));
        // BTA draws no faces towards the outside of the world. From above the roof of the Nether one looks through it
        // into the caves.
        boolean outside = cameraLayer == 0 || cameraLayer == layers - 1;
        open = wallsHide && !outside ? 1 | 1 << layers - 1 : -1;
        int x = cameraX - firstX, z = cameraZ - firstZ;
        int furthestX = Math.max(x, sizeX - 1 - x), furthestZ = Math.max(z, sizeZ - 1 - z);
        for (int distance = 0; distance <= furthestX + furthestZ; distance++) {
            for (int dx = Math.max(0, distance - furthestZ); dx <= Math.min(distance, furthestX); dx++) {
                int dz = distance - dx;
                visit(x + dx, z + dz, dx, dz);
                if (dz != 0) visit(x + dx, z - dz, dx, -dz);
                if (dx != 0) visit(x - dx, z + dz, -dx, dz);
                if (dx != 0 && dz != 0) visit(x - dx, z - dz, -dx, -dz);
            }
        }
    }

    /** @param dx,dz how far this column of the grid is from that of the camera */
    private void visit(int x, int z, int dx, int dz) {
        if (x < 0 || x >= sizeX || z < 0 || z >= sizeZ) return;
        int column = z * sizeX + x, sets = column * SETS;
        int throughX = reached[sets + THROUGH_X], throughZ = reached[sets + THROUGH_Z];
        int camera = dx == 0 && dz == 0 ? 1 << cameraLayer : 0;
        if ((throughX | throughZ | camera) == 0) return;
        int inside = frustum.layersInside(column);
        throughX &= inside;
        throughZ &= inside;
        if ((throughX | throughZ | camera) == 0) return;

        // Lines of sight that go to the east come in from the west.
        int at = contentsAt[column];
        int sideX = dx > 0 ? WEST : EAST, sideZ = dz > 0 ? NORTH : SOUTH;

        // Where they turn up or down. Those layers count as entered from the bottom or from the top.
        int up = passing(at, sideX, TOP, throughX) | passing(at, sideZ, TOP, throughZ) | camera;
        int down = passing(at, sideX, BOTTOM, throughX) | passing(at, sideZ, BOTTOM, throughZ) | camera;
        int cameraAndAbove = -1 << cameraLayer, cameraAndBelow = (2 << cameraLayer) - 1;
        up = (up & cameraAndAbove) << 1 & inside;
        down = (down & cameraAndBelow) >>> 1 & inside;
        up = spreadUp(up, passing(at, BOTTOM, TOP, inside) << 1 & inside);
        down = spreadDown(down, passing(at, TOP, BOTTOM, inside) >>> 1 & inside);

        int seen = throughX | throughZ | up | down | camera;
        reached[sets + SEEN] = seen;

        // Nothing hides what is next to the camera's own section.
        int nextX = SETS, nextZ = SETS * sizeX;
        if (dx <= 0 && x > 0) {
            reached[sets - nextX + THROUGH_X] = leaving(at, WEST, sideX, sideZ, throughX, throughZ, up, down) | camera;
        }
        if (dx >= 0 && x < sizeX - 1) {
            reached[sets + nextX + THROUGH_X] = leaving(at, EAST, sideX, sideZ, throughX, throughZ, up, down) | camera;
        }
        if (dz <= 0 && z > 0) {
            reached[sets - nextZ + THROUGH_Z] = leaving(at, NORTH, sideX, sideZ, throughX, throughZ, up, down) | camera;
        }
        if (dz >= 0 && z < sizeZ - 1) {
            reached[sets + nextZ + THROUGH_Z] = leaving(at, SOUTH, sideX, sideZ, throughX, throughZ, up, down) | camera;
        }
        addToLists(column, seen);
    }

    /** Those of some layers that let one see from one side to another. */
    private int passing(int at, int from, int to, int entered) {
        int connected = contents[at + from * SIDES + to] << 1;
        return entered & (connected | open);
    }

    /** The layers that one can leave through a side, however one has come in. */
    private int leaving(int at, int side, int sideX, int sideZ, int throughX, int throughZ, int up, int down) {
        return passing(at, sideX, side, throughX)
                | passing(at, sideZ, side, throughZ)
                | passing(at, BOTTOM, side, up)
                | passing(at, TOP, side, down);
    }

    /**
     * Goes on upwards from some layers for as long as each one lets through.
     *
     * @param next layers that can be reached from the one below them
     */
    private static int spreadUp(int from, int next) {
        // Adding a bit to a row of ones carries it to the end of the row, and changes all ones on the way.
        int entered = from << 1 & next;
        int carried = next + entered ^ next;
        return from | (carried | entered) & next;
    }

    /** The same downwards. Nothing carries that way, so this takes steps of 1, 2, 4, 8 and 16 layers. */
    private static int spreadDown(int from, int next) {
        for (int step = 1; step <= 16; step *= 2) {
            from |= from >>> step & next;
            next &= next >>> step;
        }
        return from;
    }

    // ---- Without an order, for views that do not start at one point, or start outside of the grid.

    void findAll() {
        begin();
        cameraLayer = 0;
        for (int column = 0; column < lowestSlots.length; column++) {
            int inside = frustum.layersInside(column);
            reached[column * SETS + SEEN] = inside;
            addToLists(column, inside);
        }
    }

    // ---- Results.

    private void addToLists(int column, int layersSeen) {
        int sections = layersSeen >>> 1, at = contentsAt[column];
        if ((sections & contents[at + ANYTHING]) == 0) return;
        add(all, column, sections & contents[at + ANYTHING]);
        add(solid, column, sections & contents[at + SOLID]);
        add(water, column, sections & contents[at + WATER]);
    }

    /** From the camera's section upwards, and then from the one below it downwards. */
    private void add(SlotList to, int column, int sections) {
        int lowest = lowestSlots[column], upper = -1 << Math.max(0, cameraLayer - 1);
        for (int rest = sections & upper; rest != 0; rest &= rest - 1) {
            to.add(lowest + Integer.numberOfTrailingZeros(rest) * sizeX);
        }
        for (int rest = sections & ~upper; rest != 0; ) {
            int y = 31 - Integer.numberOfLeadingZeros(rest);
            to.add(lowest + y * sizeX);
            rest ^= 1 << y;
        }
    }

    /** Whether a section was found, or would have been if there was anything in it. In sections, inside the grid. */
    boolean hasSeen(int columnX, int sectionY, int columnZ) {
        int column = (columnZ - firstZ) * sizeX + columnX - firstX;
        return (reached[column * SETS + SEEN] >>> sectionY + 1 & 1) != 0;
    }
}
