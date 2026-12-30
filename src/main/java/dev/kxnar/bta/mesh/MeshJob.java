package dev.kxnar.bta.mesh;

import net.minecraft.core.world.chunk.Chunk;

/** Builds the meshes of one column's dirty sections on one thread. */
final class MeshJob {
    static final int SECTIONS = 16;

    final MeshColumn column;
    /** Where the column was when the job was made. */
    final int x, z;
    /** The 3x3 columns around this one, by z and then x. Faces and light at the border depend on them. */
    final Chunk[] neighbours;

    /** The results by section. The thread that runs the job writes them. */
    final SectionMesh[] built = new SectionMesh[SECTIONS];

    /** Nobody wants the result any more. */
    volatile boolean isCancelled;

    // Guarded by the lock of MeshJobs until a thread takes the job.
    /** One bit per section to build. */
    int sections;
    /** A thread has begun with it. */
    boolean isTaken;
    /** This frame should show the result before ordinary terrain. */
    boolean isUrgent;
    /** Place in the {@link MeshJobQueue}, or -1. */
    int queueIndex = -1;
    /** Squared distance to the player, with a penalty behind their back. */
    double distance;

    MeshJob(MeshColumn column, Chunk[] neighbours, int sections) {
        this.column = column;
        this.neighbours = neighbours;
        this.sections = sections;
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
