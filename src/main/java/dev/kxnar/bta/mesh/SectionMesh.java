package dev.kxnar.bta.mesh;

/** Everything the game thread needs to show one rebuilt section. */
public final class SectionMesh {
    /** This section has to be built by the game thread. */
    static final SectionMesh RETRY = new SectionMesh(null, null, null, SectionOpenings.ALL);

    private static final SectionMesh CLEAR = new SectionMesh(null, null, null, SectionOpenings.ALL);

    public final MeshPacket solid, translucent;
    /** Section-local positions of blocks that carry a tile entity. */
    public final short[] tiles;
    /** Which faces of the section can be seen from which others. See {@link SectionOpenings}. */
    public final long openings;

    SectionMesh(MeshPacket solid, MeshPacket translucent, short[] tiles, long openings) {
        this.solid = solid;
        this.translucent = translucent;
        this.tiles = tiles;
        this.openings = openings;
    }

    static SectionMesh empty(short[] tiles, long openings) {
        return tiles == null && openings == SectionOpenings.ALL ? CLEAR : new SectionMesh(null, null, tiles, openings);
    }
}
