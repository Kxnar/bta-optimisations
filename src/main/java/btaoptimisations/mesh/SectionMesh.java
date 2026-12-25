package btaoptimisations.mesh;

/** Everything the game thread needs to show one rebuilt section. */
public final class SectionMesh {
    /** Not a mesh, but a request to build it again on the game thread. */
    static final SectionMesh RETRY = new SectionMesh(null, null, null, SectionOpenings.ALL);

    private static final SectionMesh CLEAR = new SectionMesh(null, null, null, SectionOpenings.ALL);

    public final MeshPacket solid, translucent;
    /** Where the block entities are, as {@link btaoptimisations.world.BlockCells#index} counts, or null. */
    public final short[] tiles;
    /** See {@link SectionOpenings}. */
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
