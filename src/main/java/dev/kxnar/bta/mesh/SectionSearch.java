package dev.kxnar.bta.mesh;

import java.util.Arrays;

/**
 * Finds the sections that can be seen, nearest first.
 *
 * <p>This is a flood fill from the camera's section. A line of sight never turns back, so the fill only steps away from
 * the camera. It enters a section through a side facing the camera and leaves through another side, if
 * {@link SectionOpenings} connects the two.
 *
 * <p><b>The bits.</b> Thousands of sections are in view in every frame, so the search handles a whole column at once. An
 * int called "layers" has one bit per section of a column. Bit 0 is the open space below the world, bit 1 the lowest
 * section, and the last bit the open space above. {@code a & b} then answers "which sections are in both" for up to 18
 * sections in one instruction. Columns are visited in order of distance, so every way into a column is known by the time
 * its turn comes.
 */
final class SectionSearch {
    /** BTA's numbers for the sides. */
    private static final int WEST = 0, EAST = 1, BOTTOM = 2, TOP = 3, NORTH = 4, SOUTH = 5, SIDES = 6;

    private final int sizeX, sizeY, sizeZ, layerCount;
    private final FrustumColumns frustum;

    /**
     * {@link #NUMBERS_PER_COLUMN} numbers per column, each with one bit per section. Here bit 0 is the lowest section, so
     * shift left by one to get layers.
     *
     * <ul>
     *   <li>{@code from * SIDES + to}: sections you can see through from one side to the other
     *   <li>{@link #ANYTHING}, {@link #SOLID}, {@link #WATER}: sections with something of that kind to draw
     * </ul>
     */
    private final char[] contents;

    private static final int ANYTHING = SIDES * SIDES, SOLID = ANYTHING + 1, WATER = ANYTHING + 2;
    private static final int NUMBERS_PER_COLUMN = 40;

    /** By z and then x of the grid: the slot of the column's lowest section, and where its {@link #contents} start. */
    private final int[] lowestSlots, contentsStarts;

    /** Three sets of layers per column. */
    private final int[] layerSets;

    private static final int ENTERED_ALONG_X = 0, ENTERED_ALONG_Z = 1, SEEN = 2, SETS_PER_COLUMN = 3;
    private int firstX, firstZ;

    /** The results. A section with both solid quads and water is in both lists. */
    final SlotList all = new SlotList(), solid = new SlotList(), water = new SlotList();

    /** Layers you can see through whatever they contain. */
    private int alwaysOpenLayers;

    private int cameraLayer;

    SectionSearch(int sizeX, int sizeY, int sizeZ) {
        if (sizeY > Character.SIZE)
            throw new IllegalArgumentException("a world with " + sizeY + " sections per column");
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        layerCount = sizeY + 2;
        frustum = new FrustumColumns(sizeX, sizeZ, layerCount);
        int columns = sizeX * sizeZ;
        contents = new char[columns * NUMBERS_PER_COLUMN];
        for (int column = 0; column < columns; column++) resetColumn(column);
        lowestSlots = new int[columns];
        contentsStarts = new int[columns];
        layerSets = new int[columns * SETS_PER_COLUMN];
        for (var list : new SlotList[] {all, solid, water}) list.setCapacity(columns * sizeY);
    }

    /** Sets which columns of the world the grid covers. Each has a fixed place in it, see {@link SectionGrid}. */
    void place(int firstX, int firstZ) {
        this.firstX = firstX;
        this.firstZ = firstZ;
        for (int z = 0; z < sizeZ; z++) {
            for (int x = 0; x < sizeX; x++) {
                int gridX = Math.floorMod(firstX + x, sizeX), gridZ = Math.floorMod(firstZ + z, sizeZ);
                lowestSlots[z * sizeX + x] = gridZ * sizeY * sizeX + gridX;
                contentsStarts[z * sizeX + x] = (gridZ * sizeX + gridX) * NUMBERS_PER_COLUMN;
            }
        }
    }

    /** A column that has left the view has no meshes and lets all lines of sight through. */
    void clearColumn(int lowestSlot) {
        resetColumn(lowestSlot / (sizeX * sizeY) * sizeX + lowestSlot % sizeX);
    }

    private void resetColumn(int column) {
        int start = column * NUMBERS_PER_COLUMN;
        Arrays.fill(contents, start, start + ANYTHING, (char) ((1 << sizeY) - 1));
        contents[start + ANYTHING] = contents[start + SOLID] = contents[start + WATER] = 0;
    }

    /** Must be called for each new mesh. */
    void describe(int slot, long openings, boolean hasSolid, boolean hasWater) {
        // Slots count x first, then y, then z.
        int row = slot / sizeX, column = row / sizeY * sizeX + slot % sizeX;
        int contentsStart = column * NUMBERS_PER_COLUMN, bit = 1 << row % sizeY, clearBit = ~bit;
        for (int pair = 0; pair < SIDES * SIDES; pair++) {
            int mask = -((int) (openings >>> pair) & 1) & bit;
            contents[contentsStart + pair] = (char) (contents[contentsStart + pair] & clearBit | mask);
        }
        set(contentsStart + ANYTHING, bit, hasSolid || hasWater);
        set(contentsStart + SOLID, bit, hasSolid);
        set(contentsStart + WATER, bit, hasWater);
    }

    private void set(int index, int bit, boolean on) {
        contents[index] = (char) (on ? contents[index] | bit : contents[index] & ~bit);
    }

    FrustumColumns frustum() {
        return frustum;
    }

    boolean isInside(int columnX, int columnZ) {
        return columnX >= firstX && columnX < firstX + sizeX && columnZ >= firstZ && columnZ < firstZ + sizeZ;
    }

    private void begin() {
        all.count = solid.count = water.count = 0;
        Arrays.fill(layerSets, 0);
    }

    // ---- From the camera outwards.

    /**
     * {@link #frustum} has to be up to date.
     *
     * @param cameraX,cameraY,cameraZ the section with the camera, which must be inside the grid
     * @param wallsHide false to look through walls. The nearest sections come first either way.
     */
    void findFrom(int cameraX, int cameraY, int cameraZ, boolean wallsHide) {
        begin();
        cameraLayer = Math.max(0, Math.min(layerCount - 1, cameraY + 1));
        // BTA draws no faces towards the outside of the world, so from above the Nether you see through its roof into
        // the caves.
        boolean isOutsideWorld = cameraLayer == 0 || cameraLayer == layerCount - 1;
        int openSpace = 1 | 1 << layerCount - 1, everyLayer = -1;
        alwaysOpenLayers = wallsHide && !isOutsideWorld ? openSpace : everyLayer;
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

    /** @param dx,dz the way from the camera's column to this one */
    private void visit(int x, int z, int dx, int dz) {
        if (x < 0 || x >= sizeX || z < 0 || z >= sizeZ) return;
        int column = z * sizeX + x, setsStart = column * SETS_PER_COLUMN;
        int enteredAlongX = layerSets[setsStart + ENTERED_ALONG_X],
                enteredAlongZ = layerSets[setsStart + ENTERED_ALONG_Z];
        int cameraBit = dx == 0 && dz == 0 ? 1 << cameraLayer : 0;
        if ((enteredAlongX | enteredAlongZ | cameraBit) == 0) return;
        int inside = frustum.layersInside(column);
        enteredAlongX &= inside;
        enteredAlongZ &= inside;
        if ((enteredAlongX | enteredAlongZ | cameraBit) == 0) return;

        if (alwaysOpenLayers == -1) {
            int entered = enteredAlongX | enteredAlongZ | cameraBit;
            int seen = throughOpenColumn(entered, inside, cameraLayer);
            layerSets[setsStart + SEEN] = seen;
            int nextX = SETS_PER_COLUMN, nextZ = SETS_PER_COLUMN * sizeX;
            if (dx <= 0 && x > 0) layerSets[setsStart - nextX + ENTERED_ALONG_X] = seen;
            if (dx >= 0 && x < sizeX - 1) layerSets[setsStart + nextX + ENTERED_ALONG_X] = seen;
            if (dz <= 0 && z > 0) layerSets[setsStart - nextZ + ENTERED_ALONG_Z] = seen;
            if (dz >= 0 && z < sizeZ - 1) layerSets[setsStart + nextZ + ENTERED_ALONG_Z] = seen;
            addToLists(column, seen);
            return;
        }

        // A line of sight going east comes in through the west side.
        int contentsStart = contentsStarts[column];
        int entranceX = dx > 0 ? WEST : EAST, entranceZ = dz > 0 ? NORTH : SOUTH;

        // Lines of sight can also climb or sink within the column. First find the layers that they leave upwards, and
        // shift by one bit to get the layers above, which they enter from below. From there, keep climbing. The same
        // downwards.
        int enteredFromBelow = canPass(contentsStart, entranceX, TOP, enteredAlongX)
                | canPass(contentsStart, entranceZ, TOP, enteredAlongZ)
                | cameraBit;
        int enteredFromAbove = canPass(contentsStart, entranceX, BOTTOM, enteredAlongX)
                | canPass(contentsStart, entranceZ, BOTTOM, enteredAlongZ)
                | cameraBit;
        // For camera layer 2: ...11111100 and 00000111.
        int cameraLayerAndAbove = -1 << cameraLayer, cameraLayerAndBelow = (2 << cameraLayer) - 1;
        enteredFromBelow = (enteredFromBelow & cameraLayerAndAbove) << 1 & inside;
        enteredFromAbove = (enteredFromAbove & cameraLayerAndBelow) >>> 1 & inside;
        enteredFromBelow = spreadUp(enteredFromBelow, canPass(contentsStart, BOTTOM, TOP, inside) << 1 & inside);
        enteredFromAbove = spreadDown(enteredFromAbove, canPass(contentsStart, TOP, BOTTOM, inside) >>> 1 & inside);

        int seen = enteredAlongX | enteredAlongZ | enteredFromBelow | enteredFromAbove | cameraBit;
        layerSets[setsStart + SEEN] = seen;

        // Nothing hides the sections next to the camera's own, so cameraBit is always added.
        int nextX = SETS_PER_COLUMN, nextZ = SETS_PER_COLUMN * sizeX;
        if (dx <= 0 && x > 0) {
            layerSets[setsStart - nextX + ENTERED_ALONG_X] = leaving(
                            contentsStart,
                            WEST,
                            entranceX,
                            entranceZ,
                            enteredAlongX,
                            enteredAlongZ,
                            enteredFromBelow,
                            enteredFromAbove)
                    | cameraBit;
        }
        if (dx >= 0 && x < sizeX - 1) {
            layerSets[setsStart + nextX + ENTERED_ALONG_X] = leaving(
                            contentsStart,
                            EAST,
                            entranceX,
                            entranceZ,
                            enteredAlongX,
                            enteredAlongZ,
                            enteredFromBelow,
                            enteredFromAbove)
                    | cameraBit;
        }
        if (dz <= 0 && z > 0) {
            layerSets[setsStart - nextZ + ENTERED_ALONG_Z] = leaving(
                            contentsStart,
                            NORTH,
                            entranceX,
                            entranceZ,
                            enteredAlongX,
                            enteredAlongZ,
                            enteredFromBelow,
                            enteredFromAbove)
                    | cameraBit;
        }
        if (dz >= 0 && z < sizeZ - 1) {
            layerSets[setsStart + nextZ + ENTERED_ALONG_Z] = leaving(
                            contentsStart,
                            SOUTH,
                            entranceX,
                            entranceZ,
                            enteredAlongX,
                            enteredAlongZ,
                            enteredFromBelow,
                            enteredFromAbove)
                    | cameraBit;
        }
        addToLists(column, seen);
    }

    /**
     * The frustum cuts out one continuous interval of layers. Without walls we can climb from the lowest upward
     * step to the top of that interval, and descend from the highest downward step to the bottom. Check the first
     * step separately because the camera itself can be outside the frustum.
     */
    static int throughOpenColumn(int entered, int inside, int cameraLayer) {
        int up = (entered & -1 << cameraLayer) << 1 & inside;
        int down = (entered & (2 << cameraLayer) - 1) >>> 1 & inside;
        int above = -Integer.lowestOneBit(up);
        int below = down == 0 ? 0 : -1 >>> Integer.numberOfLeadingZeros(down);
        return entered | (above | below) & inside;
    }

    /** The layers out of {@code entered} that you can see through from one side to another. */
    private int canPass(int contentsStart, int from, int to, int entered) {
        int connected = contents[contentsStart + from * SIDES + to] << 1;
        return entered & (connected | alwaysOpenLayers);
    }

    /** The layers that a line of sight can leave through this side, whichever way it came in. */
    private int leaving(
            int contentsStart,
            int side,
            int entranceX,
            int entranceZ,
            int enteredAlongX,
            int enteredAlongZ,
            int enteredFromBelow,
            int enteredFromAbove) {
        return canPass(contentsStart, entranceX, side, enteredAlongX)
                | canPass(contentsStart, entranceZ, side, enteredAlongZ)
                | canPass(contentsStart, BOTTOM, side, enteredFromBelow)
                | canPass(contentsStart, TOP, side, enteredFromAbove);
    }

    /**
     * Climbs from the layers in {@code from} until something blocks the way.
     *
     * <p>WHAT THE FUCK IS THIS, you ask, and so do I every time. It is a loop without a loop. Adding 1 to 0111 gives
     * 1000: the carry runs through all the ones and stops at the first zero. Here the ones are layers that let you
     * through, so the carry climbs for us. XOR shows which bits it flipped on the way.
     *
     * <pre>
     *   from          00001   we are in layer 0
     *   next          01110   layers 1 to 3 can be entered from the layer below them
     *   entered       00010   from << 1 & next, the first step
     *   next+entered  10000   the carry ran through layers 1 to 3
     *   ^ next        11110   the bits that changed
     *   & next        01110   without the one it stopped at
     *   | from        01111
     * </pre>
     *
     * {@code | entered} is needed if two climbs meet in one row of ones: a bit added to a carry flips back to what it was.
     *
     * @param next layers that can be entered from the layer below them
     */
    private static int spreadUp(int from, int next) {
        int entered = from << 1 & next;
        int carried = next + entered ^ next;
        return from | (carried | entered) & next;
    }

    /**
     * The same downwards. A carry only runs upwards, so this doubles the distance in each step instead.
     *
     * <pre>
     *   from 1000, next 0111
     *   step 1: from = 1000 | 0100 = 1100. next = 0111 & 0011 = 0011, the layers you can enter from two above.
     *   step 2: from = 1100 | 0011 = 1111
     * </pre>
     *
     * @param next layers that can be entered from the layer above them
     */
    private static int spreadDown(int from, int next) {
        for (int step = 1; step <= 16; step *= 2) {
            from |= from >>> step & next;
            next &= next >>> step;
        }
        return from;
    }

    /** Everything in the picture, in no order. For views without a single eye point, or with one outside the grid. */
    void findAll() {
        begin();
        cameraLayer = 0;
        for (int column = 0; column < lowestSlots.length; column++) {
            int inside = frustum.layersInside(column);
            layerSets[column * SETS_PER_COLUMN + SEEN] = inside;
            addToLists(column, inside);
        }
    }

    // ---- Results.

    private void addToLists(int column, int layersSeen) {
        // Layer 1 is section 0.
        int sections = layersSeen >>> 1, contentsStart = contentsStarts[column];
        if ((sections & contents[contentsStart + ANYTHING]) == 0) return;
        add(all, column, sections & contents[contentsStart + ANYTHING]);
        add(solid, column, sections & contents[contentsStart + SOLID]);
        add(water, column, sections & contents[contentsStart + WATER]);
    }

    /**
     * Adds one slot per bit, from the camera's section upwards and then from the one below it downwards.
     * {@code rest & rest - 1} clears the lowest bit that is set.
     */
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

    /** Whether this section can be seen, even if it is empty. It must be inside the grid. */
    boolean hasSeen(int columnX, int sectionY, int columnZ) {
        int column = (columnZ - firstZ) * sizeX + columnX - firstX;
        return (layerSets[column * SETS_PER_COLUMN + SEEN] >>> sectionY + 1 & 1) != 0;
    }
}
