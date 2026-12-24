package dev.kxnar.bta.mesh;

/** One column of BTA's renderer grid, and which of its 16 sections need a new mesh. Only the game thread uses it. */
final class MeshColumn {
    /** The chunk that this column of the grid currently shows. */
    int x, z;

    // One bit per section.
    /** Changed since the last job began, so another build is needed. */
    int dirty;
    /** What is on screen is out of date. Includes sections that a job is building right now. */
    int outdated;
    /** Has been shown at least once. */
    int shown;

    /** The job that builds sections of this column, if there is one. */
    MeshJob job;

    /** Wants a job, but may lack a neighbour. */
    boolean waiting;
    /** Index in the list of waiting columns. */
    int waitingIndex;
    /** Something changed since the scheduler last tried to make a job. */
    boolean recheck;
    /** The player changed something here, which this frame should show. */
    boolean edited;
    /** Only the lowest section of the grid has moved here so far. See {@link MeshScheduler#lag}. */
    boolean sectionsLag = RendererChoice.DIRECT;
}
