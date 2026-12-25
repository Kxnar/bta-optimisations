package btaoptimisations.mesh;

import btaoptimisations.startup.RendererChoice;

/** One column of the {@link SectionGrid}, and which of its sections need a new mesh. Only the game thread uses it. */
final class MeshColumn {
    /** The slot of its lowest section, which never changes. */
    final int lowestSlot;

    MeshColumn(int lowestSlot) {
        this.lowestSlot = lowestSlot;
    }

    /** The column of chunks that it shows. */
    int x = Integer.MIN_VALUE, z = Integer.MIN_VALUE;

    // These three have one bit per section.

    /** Changed, and not part of a job yet. */
    int dirty;
    /** Out of date on the screen. Includes sections that a job is building right now. */
    int outdated;
    /** Shown at least once. */
    int shown;

    /** The job that builds sections of this column, or null. */
    MeshJob job;

    /** Needs a job, but may lack a neighbour. */
    boolean isWaiting;
    /** Index in the list of waiting columns. */
    int waitingIndex;
    /** Something has changed since the scheduler last tried to make a job. */
    boolean needsCheck;
    /** The player has changed something here, which this frame should show. */
    boolean isEdited;
    /** Only the lowest section has moved here so far. See {@link SectionGrid#leaveBehind}. */
    boolean isLeftBehind = RendererChoice.VULKAN;
}
