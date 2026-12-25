package btaoptimisations.mesh;

import java.nio.ByteBuffer;

/**
 * The finished mesh of a section, either of its solid quads or of its translucent ones. A worker makes it, and the game
 * thread only has to copy it.
 */
public final class MeshPacket {
    /** Quads are sorted into runs: first those without holes by {@link QuadFacing}, then those that may have some. */
    static final int RUNS = 2 * QuadFacing.COUNT;

    /** Sizes and addresses are in units of this many bytes. */
    private static final int UNIT = 16;

    /** From {@link MeshPacketEncoder} for Vulkan, and otherwise BTA's vertices. Null in a {@link #description}. */
    private ByteBuffer data;

    private final int size;
    public final int quads;
    /** Where each run begins, and at last the number of quads. Null if the quads are in BTA's order. */
    final int[] starts;
    /** See {@link MeshBounds}. */
    public final long bounds;
    /** Whether all quads are level, at the same height and do not overlap, as on the surface of a lake. */
    public final boolean flat;

    MeshPacket(ByteBuffer data, int size, int quads, int[] starts, long bounds, boolean flat) {
        this.data = data;
        this.size = size;
        this.quads = quads;
        this.starts = starts;
        this.bounds = bounds;
        this.flat = flat;
    }

    /** The same without the data. */
    MeshPacket description() {
        return new MeshPacket(null, size, quads, starts, bounds, flat);
    }

    public int units() {
        return (size + UNIT - 1) / UNIT;
    }

    public ByteBuffer data() {
        return data.slice(0, size).order(data.order());
    }

    /** Must be called once the data is no longer needed. */
    public void release() {
        if (data != null) MeshPacketPool.give(data);
        data = null;
    }

    /** A renderer's own memory for meshes. */
    public interface Store {
        /** Copies a mesh. Returns its address in units of 16 bytes. */
        int put(MeshPacket packet);

        void free(int address, int units);

        /** The view now has this many columns of chunks. */
        default void expect(int columns) {}

        /** What the textures of blocks look like now, or null if it does not matter. */
        default AtlasTransparency atlasTransparency() {
            return null;
        }
    }
}
