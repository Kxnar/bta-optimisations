package dev.kxnar.bta.worldgen;

/** What a worker does for a column. */
enum ColumnJob {
    SAVE("save", 0),
    /** Reads the column from the save or generates its terrain. */
    MAKE_TERRAIN("raw", ChunkPipeline.TERRAIN_RING),
    /** Runs BTA's decorator, which may write anywhere in the 3x3 around the column. */
    DECORATE("decorate", ChunkPipeline.DECORATE_RING),
    SOLVE_LIGHT("light", 0),
    /** Places what a structure further away has left for this column. */
    APPLY_DISTANT_WRITES("spill", ChunkPipeline.TERRAIN_RING);

    /** In the statistics that are printed when a world closes. */
    final String label;
    /** How far a finished column can be away and still need this job. */
    final int ring;

    ColumnJob(String label, int ring) {
        this.label = label;
        this.ring = ring;
    }
}
