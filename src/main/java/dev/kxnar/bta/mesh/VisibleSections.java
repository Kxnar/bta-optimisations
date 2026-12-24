package dev.kxnar.bta.mesh;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.TilePos;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/**
 * The meshes of all sections around the player, and which of them the camera can see.
 *
 * <p>A section is known by its slot, which is its index in the array of BTA's renderer. A slot shows another section once
 * the player has moved on.
 *
 * <p>Two faces that meet can leave out a pixel between them. BTA then shows what is behind it, even if that is a cave to
 * which no line of sight leads. So unless caves=fast is set, all sections in the picture count as visible, and the search
 * only puts them in order: whatever hides a part of another section comes before it.
 *
 * <p>Only one thread at a time may use this. The renderer borrows it for its own thread with {@link #lend}.
 */
public final class VisibleSections {
    private static final boolean CAVES_ARE_HIDDEN = "fast".equals(System.getProperty("btaopt.caves"));
    private static final boolean SEARCH = !Boolean.getBoolean("btaopt.disable.occlusion");
    /** BTA assumes that geometry reaches at most this far out of its section. */
    private static final int FURTHEST_OUTSIDE = 6;

    public static final VisibleSections MAIN = new VisibleSections();

    // ---- The meshes.

    /** What it takes to draw the solid quads. */
    public SectionTable table = new SectionTable(0);
    /** Descriptions of the packets by slot, without their data, or null. */
    public MeshPacket[] solid = new MeshPacket[0], water = new MeshPacket[0];
    /** Where the renderer has put the packets. */
    public int[] solidAddress = new int[0], waterAddress = new int[0];
    /** Whether something is known about a slot. */
    private boolean[] isKnown = new boolean[0];
    /** Slots with geometry outside of their section, which the search does not account for. */
    private final IntOpenHashSet reachingOut = new IntOpenHashSet();

    private MeshPacket.Store store;
    private int packets;

    // ---- What the camera sees.

    /** Sections with anything to draw, and those of them with solid quads and with water. The nearest are first. */
    public SlotList visible, visibleSolid, visibleWater;
    /** Where the camera was at the last {@link #update}. */
    public double eyeX, eyeY, eyeZ;
    /** Whether all lines of sight meet in the camera, so that nobody sees the back of a face. */
    public boolean hasOneEye;
    /** Whether no section comes before one that hides a part of it. */
    public boolean isOrdered;
    /** Changes with any of these. */
    public long version;

    /** Whether to leave out what no line of sight leads to. */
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

    /** @param store whoever draws the meshes, or null to only keep track of them */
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
        for (int slot = 0; slot < solid.length; slot++) clear(slot);
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        int slots = sizeX * sizeY * sizeZ;
        table = new SectionTable(slots);
        solid = new MeshPacket[slots];
        water = new MeshPacket[slots];
        solidAddress = new int[slots];
        waterAddress = new int[slots];
        isKnown = new boolean[slots];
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

    /** The grid now covers the columns of chunks from here on. */
    void place(int firstX, int firstZ) {
        takeBack();
        this.firstX = firstX;
        this.firstZ = firstZ;
        search.place(firstX, firstZ);
        isOutdated = true;
    }

    /** Forgets all sections of a column. */
    void clearColumn(int lowestSlot) {
        for (int y = 0; y < sizeY; y++) clear(lowestSlot + y * sizeX);
    }

    /** Forgets a section. Until it gets a new mesh, one can see through it. */
    void clear(int slot) {
        takeBack();
        if (!isKnown[slot]) return;
        solid[slot] = discard(solid[slot], solidAddress[slot]);
        water[slot] = discard(water[slot], waterAddress[slot]);
        reachingOut.remove(slot);
        search.describe(slot, SectionOpenings.ALL, false, false);
        isKnown[slot] = false;
        isOutdated = true;
    }

    private MeshPacket discard(MeshPacket packet, int address) {
        if (packet == null) return null;
        if (store != null) store.free(address, packet.units());
        packets--;
        return null;
    }

    /** Gives a slot the mesh of the section at x y z, in blocks. */
    void show(int slot, int x, int y, int z, SectionMesh mesh) {
        clear(slot);
        table.setPosition(slot, x, y, z);
        if (mesh.solid != null) {
            solidAddress[slot] = keep(slot, mesh.solid);
            solid[slot] = mesh.solid.description();
            table.setSolid(slot, solidAddress[slot], solid[slot]);
        }
        if (mesh.translucent != null) {
            waterAddress[slot] = keep(slot, mesh.translucent);
            water[slot] = mesh.translucent.description();
        }
        search.describe(slot, mesh.openings, mesh.solid != null, mesh.translucent != null);
        isKnown[slot] = true;
        isOutdated = true;
    }

    private int keep(int slot, MeshPacket packet) {
        int address = store == null ? 0 : store.put(packet);
        packet.release();
        packets++;
        if (!MeshBounds.areWithinSection(packet.bounds)) reachingOut.add(slot);
        return address;
    }

    /** How many meshes there are, for the debug screen. */
    public int packets() {
        return packets;
    }

    // ---- Another thread can have all this until the end of the frame.

    private Runnable borrower;

    /** @param waitForIt returns once the other thread is done */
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

    /** Updates everything for BTA's current matrices, which are relative to this camera. */
    public void updateForGame(World world, double x, double y, double z) {
        var view = GLRenderer.viewM4f().mul(GLRenderer.modelM4f(), new Matrix4f());
        update(GLRenderer.projectionM4f(), view, x, y, z, isBuried(world, x, y, z));
    }

    /** Whether the camera is so close to a solid block that it might look out of it. No wall hides anything then. */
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
        boolean sameView = x == lastX && y == lastY && z == lastZ && clip.equals(lastClip);
        if (sameView && !isOutdated && isBuried == lastBuried && wallsHide == lastWallsHide) return;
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
        addThoseReachingOut();
    }

    /** With a perspective, all lines of sight meet in one point. BTA's camera is not always at x y z. */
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

    private void addThoseReachingOut() {
        for (var slots = reachingOut.iterator(); slots.hasNext(); ) {
            int slot = slots.nextInt();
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
