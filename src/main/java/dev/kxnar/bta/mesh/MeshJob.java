package dev.kxnar.bta.mesh;

import net.minecraft.core.world.chunk.Chunk;

/** Builds the meshes of one column's dirty sections on one thread. */
final class MeshJob {
    static final int SECTIONS = 16;

    final MeshColumn column;
    /** The 3x3 columns around this one, by z and then x. Faces and light at the border depend on them. */
    final Chunk[] neighbours = new Chunk[9];

    final int x, z;
    /** The results by section. The thread that runs the job writes them. */
    final SectionMesh[] built = new SectionMesh[SECTIONS];

    // The scheduler's lock guards these until a thread takes the job.
    /** One bit per section to build. */
    int sections;
    /** Place in the {@link MeshJobQueue}, or -1. */
    int queueIndex = -1;
    /** A thread has begun with it. */
    boolean taken;
    /** It belongs to something that the player just did, and the frame waits for it. */
    boolean urgent;
    /** Squared distance to the player, with a penalty behind their back. */
    double distance;

    /** Nobody wants the result any more. */
    volatile boolean cancelled;

    MeshJob(MeshColumn column) {
        this.column = column;
        x = column.x;
        z = column.z;
    }

    /** Frees the memory of results that will not be shown. */
    void releaseResults() {
        for (int y = 0; y < SECTIONS; y++) {
            var mesh = built[y];
            if (mesh == null) continue;
            if (mesh.solid != null) mesh.solid.release();
            if (mesh.translucent != null) mesh.translucent.release();
            built[y] = null;
        }
    }
}
