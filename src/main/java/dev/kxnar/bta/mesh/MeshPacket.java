package dev.kxnar.bta.mesh;

import java.nio.ByteBuffer;

/** One finished render pass of a section, made on a worker and only copied by the game thread. */
public final class MeshPacket {
    /** Set in {@link #flags} when quads name a template of their own instead of a shared cube face. */
    public static final int TABLE = 0x80000000;

    /** Device words, or BTA's own vertices when {@link #raw}. Null when backed by {@link #direct}. */
    public final byte[] data;
    /** Pooled off-heap device words for Vulkan packets; returned via {@link #release()}. */
    public ByteBuffer direct;

    public final int size, quads, flags;
    /**
     * First quad of each run of equal facing, then the number of quads. Runs are
     * in {@link QuadFacing#ORDER}, first those without holes and then all others. Null if the quads keep BTA's order throughout.
     */
    public final int[] starts;
    /** Extent in blocks from the section's corner, rounded outwards. x0 y0 z0 x1 y1 z1. */
    public final byte[] box;

    public final boolean raw;
    /** All quads are level, at the same height and next to each other, like the surface of a lake. */
    public final boolean flat;
    /** How many faces of blocks the quads stand for. More than {@link #quads} if any of them was merged across several blocks. */
    public final int faces;

    MeshPacket(byte[] data, int size, int quads, int flags, int[] starts, byte[] box, boolean raw, boolean flat) {
        this(data, null, size, quads, flags, starts, box, raw, flat, quads);
    }

    MeshPacket(
            byte[] data,
            ByteBuffer direct,
            int size,
            int quads,
            int flags,
            int[] starts,
            byte[] box,
            boolean raw,
            boolean flat,
            int faces) {
        this.data = data;
        this.direct = direct;
        this.size = size;
        this.quads = quads;
        this.flags = flags;
        this.starts = starts;
        this.box = box;
        this.raw = raw;
        this.flat = flat;
        this.faces = faces;
    }

    /** Return any pooled off-heap buffer once uploaded or discarded. */
    public void release() {
        ByteBuffer d = direct;
        if (d != null) {
            direct = null;
            MeshPacketPool.give(d);
        }
    }

    /** The same description without the data, once that is stored. */
    MeshPacket trim() {
        return data == null && direct == null
                ? this
                : new MeshPacket(null, null, size, quads, flags, starts, box, raw, flat, faces);
    }

    /** Words of 16 bytes at the end of a packet with merged quads: see {@link MeshPacketEncoder}. */
    static int index(int quads) {
        return 1 + (quads + 7 >> 3);
    }

    /** Where that begins, in words from the start of the packet. */
    public int index() {
        return (size >> 4) - index(quads);
    }

    /** Whether some of this section's geometry lies in a neighbouring section. */
    public boolean loose() {
        if (box == null) return true;
        for (int i = 0; i < 3; i++) if (box[i] < 0 || box[i + 3] > 16) return true;
        return false;
    }

    /** Whoever keeps geometry once it leaves the game thread's hands. */
    public interface Store {
        /** Returns where the packet starts, in 16-byte words. */
        int put(MeshPacket packet);

        void free(int at, int words);
        /** The view now has this many columns. */
        default void expect(int columns) {}
        /** What the block atlas looks like now, or null if it does not matter. */
        default AtlasTransparency atlasTransparency() {
            return null;
        }
        /** Whether the renderer can draw tiled greedy-meshed quads. */
        default boolean greedy() {
            return false;
        }
    }
}
