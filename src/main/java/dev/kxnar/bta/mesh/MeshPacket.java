package dev.kxnar.bta.mesh;

import java.nio.ByteBuffer;

/**
 * The finished mesh of a section, either of its solid quads or of its translucent ones. A worker makes it, and the game
 * thread only has to copy it.
 */
public final class MeshPacket {
    /**
     * Quads that never have holes and those that might are apart, and each half is sorted by {@link QuadFacing}. So there
     * are this many runs of quads.
     */
    static final int RUNS = 2 * QuadFacing.COUNT;

    /** What an address counts, in bytes. */
    private static final int UNIT = 16;

    /** For Vulkan what {@link MeshPacketEncoder} makes, otherwise BTA's vertices. Null in a mere description. */
    private ByteBuffer data;

    private final int size;
    public final int quads;
    /** Where each run begins, and at last the number of quads. Null if the quads are in BTA's order. */
    final int[] starts;
    /** See {@link MeshBounds}. */
    public final long bounds;
    /** Whether it is the surface of a lake: all quads are level, at the same height and next to each other. */
    public final boolean flat;

    MeshPacket(ByteBuffer data, int size, int quads, int[] starts, long bounds, boolean flat) {
        this.data = data;
        this.size = size;
        this.quads = quads;
        this.starts = starts;
        this.bounds = bounds;
        this.flat = flat;
    }

    /** Everything but the data. */
    MeshPacket description() {
        return new MeshPacket(null, size, quads, starts, bounds, flat);
    }

    /** How much space it takes, in units of 16 bytes. */
    public int units() {
        return (size + UNIT - 1) / UNIT;
    }

    /** From the first byte to the last. */
    public ByteBuffer data() {
        return data.slice(0, size).order(data.order());
    }

    /** Has to be called once nobody needs the data any more. */
    public void release() {
        if (data != null) MeshPacketPool.give(data);
        data = null;
    }

    /** A renderer that keeps meshes in a memory of its own. */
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
