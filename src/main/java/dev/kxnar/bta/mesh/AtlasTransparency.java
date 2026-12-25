package dev.kxnar.bta.mesh;

import dev.kxnar.bta.texture.TexelBits;

/**
 * Which parts of the block atlas have no holes, no glow and no colour mask, so that the shader does not have to look.
 * Taken when the world gets a new set of meshes, as it does after every change of the textures. Moving pictures may
 * get holes later, so they count as having some.
 */
public final class AtlasTransparency {
    /** For meshes made from now on. Null as long as nothing is known. */
    static volatile AtlasTransparency current;

    /** Texels that are not opaque, that glow, and that the colour of the biome applies to. */
    public final TexelBits holes, glow, mask;
    /** Icons per row and column if all have the same size, for merged quads. Otherwise 0. */
    public int columns, rows;
    /** Whether a later change of the textures has put a hole, glow or mask where there was none. */
    public volatile boolean outdated;

    public AtlasTransparency(TexelBits holes, TexelBits glow, TexelBits mask) {
        this.holes = holes;
        this.glow = glow;
        this.mask = mask;
    }

    /** From now on, this area can have anything. */
    public void addMovingPicture(int x, int y, int width, int height) {
        holes.fill(x, y, width, height);
        glow.fill(x, y, width, height);
        mask.fill(x, y, width, height);
    }

    /** Looks at the textures again. Game thread. */
    static void refresh() {
        var store = VisibleSections.MAIN.store();
        current = store == null ? null : store.atlasTransparency();
    }
}
