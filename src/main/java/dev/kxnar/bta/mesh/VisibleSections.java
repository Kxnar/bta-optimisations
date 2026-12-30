package dev.kxnar.bta.mesh;

import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.TilePos;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/**
 * The meshes of all sections around the player, and which of them the camera can see. Sections are identified by their
 * slot, see {@link SectionGrid#sections}.
 *
 * <p>Why sections behind walls count as visible: rounding can leave a pixel uncovered where two faces meet, and BTA then
 * shows whatever is behind it, even a closed cave. To match that, all sections in the picture are drawn, and the search
 * only sorts them so that a section comes before those it hides. The option caves=fast leaves out the caves.
 *
 * <p>Only one thread at a time may use this. The renderer borrows it for its own thread with {@link #lend}.
 */
public final class VisibleSections {
    private static final boolean CAVES_ARE_HIDDEN = "fast".equals(System.getProperty("btaopt.caves"));
    private static final boolean SEARCH = !Boolean.getBoolean("btaopt.disable.occlusion");
    /** Only caves=fast uses the connections between faces. Other searches see through every wall. */
    static final boolean NEEDS_OPENINGS = SEARCH && CAVES_ARE_HIDDEN;
    /** BTA assumes that geometry reaches at most this far out of its section. */
    private static final int FURTHEST_OUTSIDE = 6;

    public static final VisibleSections MAIN = new VisibleSections();

    // ---- The meshes.

    public SectionTable table = new SectionTable(0);
    public WaterTable waterTable = new WaterTable(0);
    /** By slot: the meshes without their data, or null. */
    public MeshPacket[] solid = new MeshPacket[0], water = new MeshPacket[0];
    /** By slot: where the renderer has put them, in units of 16 bytes. */
    public int[] solidAddress = new int[0], waterAddress = new int[0];
    /** Slots with geometry outside their section. The search does not know about that, so they are added at the end. */
    // Link slots in insertion order so removal takes constant time without reordering translucent draws.
    private int firstOutside = -1, lastOutside = -1;

    private int[] nextOutside = new int[0], previousOutside = new int[0];

    private MeshPacket.Store store;
    private int packets;

    // ---- What the camera sees.

    /** The nearest first, if {@link #isOrdered}. The other two lists are parts of the first. */
    public SlotList visible, visibleSolid, visibleWater;
    /** Where the camera was at the last {@link #update}. */
    public double eyeX, eyeY, eyeZ;
    /** Whether all lines of sight start at one point. If not, the camera could see the backs of faces. */
    public boolean hasOneEye;
    /** Whether each section comes before those it hides. */
    public boolean isOrdered;
    /** Goes up whenever any of the above changes. */
    public long version;

    /** Whether to leave out sections behind walls. */
    boolean wallsHide = CAVES_ARE_HIDDEN;

    private SectionSearch search = new SectionSearch(0, 0, 0);
    private int sizeX, sizeY, sizeZ, firstX, firstZ;

    // What the last search was made for.
    private final Matrix4f clip = new Matrix4f(), lastClip = new Matrix4f();
    private double lastX, lastY, lastZ;
    private boolean lastBuried, lastWallsHide, isOutdated = true;

    public VisibleSections() {
        setLists();
    }

    /** @param store where to put the meshes, or null to only keep track of them */
    public void setStore(MeshPacket.Store store) {
        this.store = store;
    }

    public MeshPacket.Store store() {
        return store;
    }

    // ---- Changes.

    /** BTA has made a new grid, which is empty. */
    void resize(int sizeX, int sizeY, int sizeZ) {
        takeBack();
        for (int slot = 0; slot < solid.length; slot++) discardMeshes(slot);
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        int slots = sizeX * sizeY * sizeZ;
        table = new SectionTable(slots);
        waterTable = new WaterTable(slots);
        solid = new MeshPacket[slots];
        water = new MeshPacket[slots];
        nextOutside = new int[slots];
        previousOutside = new int[slots];
        solidAddress = new int[slots];
        waterAddress = new int[slots];
        search = new SectionSearch(sizeX, sizeY, sizeZ);
        setLists();
        isOutdated = true;
        if (store != null) store.expect(sizeX * sizeZ);
    }

    private void setLists() {
        visible = search.all;
        visibleSolid = search.solid;
        visibleWater = search.water;
    }

    /** @param firstX,firstZ the lowest column of chunks in the grid */
    void place(int firstX, int firstZ) {
        takeBack();
        this.firstX = firstX;
        this.firstZ = firstZ;
        search.place(firstX, firstZ);
        isOutdated = true;
    }

    void clearColumn(int lowestSlot) {
        takeBack();
        for (int y = 0; y < sizeY; y++) discardMeshes(lowestSlot + y * sizeX);
        search.clearColumn(lowestSlot);
        isOutdated = true;
    }

    /** The caller replaces the search data for this section or its whole column. */
    private void discardMeshes(int slot) {
        if (reachesOut(solid[slot]) || reachesOut(water[slot])) {
            int previous = previousOutside[slot], next = nextOutside[slot];
            if (previous < 0) firstOutside = next;
            else nextOutside[previous] = next;
            if (next < 0) lastOutside = previous;
            else previousOutside[next] = previous;
        }
        solid[slot] = discard(solid[slot], solidAddress[slot]);
        water[slot] = discard(water[slot], waterAddress[slot]);
    }

    private static boolean reachesOut(MeshPacket packet) {
        return packet != null && !MeshBounds.areWithinSection(packet.bounds);
    }

    private MeshPacket discard(MeshPacket packet, int address) {
        if (packet == null) return null;
        if (store != null) store.free(address, packet.units());
        packets--;
        return null;
    }

    /** @param x,y,z the corner of the section in blocks */
    void show(int slot, int x, int y, int z, SectionMesh mesh) {
        takeBack();
        discardMeshes(slot);
        table.setPosition(slot, x, y, z);
        if (mesh.solid != null) {
            solidAddress[slot] = keep(mesh.solid);
            solid[slot] = mesh.solid;
            table.setSolid(slot, solidAddress[slot], solid[slot]);
        }
        if (mesh.translucent != null) {
            waterAddress[slot] = keep(mesh.translucent);
            water[slot] = mesh.translucent;
            waterTable.set(slot, x, y, z, waterAddress[slot], water[slot]);
        }
        if (reachesOut(mesh.solid) || reachesOut(mesh.translucent)) {
            previousOutside[slot] = lastOutside;
            nextOutside[slot] = -1;
            if (lastOutside < 0) firstOutside = slot;
            else nextOutside[lastOutside] = slot;
            lastOutside = slot;
        }
        search.describe(slot, mesh.openings, mesh.solid != null, mesh.translucent != null);
        isOutdated = true;
    }

    private int keep(MeshPacket packet) {
        int address = store == null ? 0 : store.put(packet);
        packet.release();
        packets++;
        return address;
    }

    public int packets() {
        return packets;
    }

    // ---- Lending it to another thread for the rest of a frame.

    private Runnable borrower;

    /** @param waitForIt has to return once the other thread is done */
    public void lend(Runnable waitForIt) {
        borrower = waitForIt;
    }

    public void takeBack() {
        var waitForIt = borrower;
        if (waitForIt == null) return;
        borrower = null;
        waitForIt.run();
    }

    // ---- The grid, in columns of chunks.

    public int firstX() {
        return firstX;
    }

    public int firstZ() {
        return firstZ;
    }

    public int width() {
        return sizeX;
    }

    // ---- Finding what the camera sees.

    /** Updates the visible sections for BTA's current matrices, which are relative to this position. */
    public void updateForGame(World world, double x, double y, double z) {
        var view = GLRenderer.viewM4f().mul(GLRenderer.modelM4f(), new Matrix4f());
        update(GLRenderer.projectionM4f(), view, x, y, z, isBuried(world, x, y, z));
    }

    /** Whether the camera is inside a solid block or almost. It can then see through walls. */
    public static boolean isBuried(World world, double x, double y, double z) {
        double reach = 0.1;
        var block = new TilePos();
        int lastX = (int) Math.floor(x + reach),
                lastY = (int) Math.floor(y + reach),
                lastZ = (int) Math.floor(z + reach);
        for (int blockX = (int) Math.floor(x - reach); blockX <= lastX; blockX++) {
            for (int blockY = (int) Math.floor(y - reach); blockY <= lastY; blockY++) {
                for (int blockZ = (int) Math.floor(z - reach); blockZ <= lastZ; blockZ++) {
                    if (blockY < 0 || blockY > 255) continue;
                    block.set(blockX, blockY, blockZ);
                    if (world.isBlockLoaded(block) && world.isBlockOpaqueCube(block)) return true;
                }
            }
        }
        return false;
    }

    /**
     * @param projection from the camera's space to the picture, with a depth from -1 to 1
     * @param view from positions relative to x y z to the camera's space
     */
    public void update(Matrix4f projection, Matrix4f view, double x, double y, double z, boolean isBuried) {
        if (solid.length == 0) return;
        projection.mul(view, clip);
        boolean isSameView = x == lastX && y == lastY && z == lastZ && clip.equals(lastClip);
        if (isSameView && !isOutdated && isBuried == lastBuried && wallsHide == lastWallsHide) return;
        isOutdated = false;
        lastClip.set(clip);
        lastX = x;
        lastY = y;
        lastZ = z;
        lastBuried = isBuried;
        lastWallsHide = wallsHide;
        version++;

        findEye(projection, view, x, y, z);
        search.frustum().update(clip, x, y, z, firstX, firstZ);
        int eyeSectionX = (int) Math.floor(eyeX / 16), eyeSectionZ = (int) Math.floor(eyeZ / 16);
        isOrdered = hasOneEye && search.isInside(eyeSectionX, eyeSectionZ);
        if (isOrdered) {
            int eyeSectionY = (int) Math.floor(eyeY / 16);
            search.findFrom(eyeSectionX, eyeSectionY, eyeSectionZ, SEARCH && wallsHide && !isBuried);
        } else {
            search.findAll();
        }
        addReachingOut();
    }

    /** Finds the point where all lines of sight start. It is not always BTA's camera position, as with view bobbing. */
    private void findEye(Matrix4f projection, Matrix4f view, double x, double y, double z) {
        hasOneEye = projection.m33() == 0
                && projection.m23() != 0
                && view.isAffine()
                && clip.isFinite()
                && view.determinant3x3() > 0;
        if (!hasOneEye) return;
        var eye = view.invertAffine(new Matrix4f()).transform(new Vector4f(0, 0, 0, 1));
        eyeX = x + eye.x;
        eyeY = y + eye.y;
        eyeZ = z + eye.z;
    }

    private void addReachingOut() {
        for (int slot = firstOutside; slot >= 0; slot = nextOutside[slot]) {
            int x = table.x(slot), y = table.y(slot), z = table.z(slot);
            boolean isListed = search.isInside(x >> 4, z >> 4) && search.hasSeen(x >> 4, y >> 4, z >> 4);
            if (isListed) continue;
            int low = -FURTHEST_OUTSIDE, high = 16 + FURTHEST_OUTSIDE;
            if (!search.frustum().touches(x + low, y + low, z + low, x + high, y + high, z + high)) continue;
            visible.add(slot);
            if (solid[slot] != null) visibleSolid.add(slot);
            if (water[slot] != null) visibleWater.add(slot);
        }
    }
}
