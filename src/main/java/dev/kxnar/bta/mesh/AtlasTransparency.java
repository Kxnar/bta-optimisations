package dev.kxnar.bta.mesh;

import dev.kxnar.bta.texture.TexelBits;

/**
 * Which parts of the block atlas have holes, glow or a colour mask. Faces without them get a cheaper shader. Animated
 * textures may get some later, so they count as having all three.
 */
public final class AtlasTransparency {
    /** For new meshes. Null while nothing is known. */
    static volatile AtlasTransparency current;

    /** Texels that are not opaque, that glow, and that take the biome's colour. */
    public final TexelBits holes, glow, mask;
    /** Set once a texture gets a hole, glow or mask where there was none. Meshes that rely on this are then wrong. */
    public volatile boolean outdated;
    /** Adding an animation changes this snapshot even when the same atlas is used again. */
    volatile int animationCount;

    public AtlasTransparency(TexelBits holes, TexelBits glow, TexelBits mask) {
        this.holes = holes;
        this.glow = glow;
        this.mask = mask;
    }

    public void addAnimatedTexture(int x, int y, int width, int height) {
        holes.fill(x, y, width, height);
        glow.fill(x, y, width, height);
        mask.fill(x, y, width, height);
        animationCount++;
    }

    /** Game thread only. */
    static void refresh() {
        var store = VisibleSections.MAIN.store();
        current = store == null ? null : store.atlasTransparency();
    }
}
