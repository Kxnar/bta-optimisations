package btaoptimisations.mesh;

import static btaoptimisations.mesh.RotatedModel.BOTTOM;
import static btaoptimisations.mesh.RotatedModel.BOTTOM_LEFT;
import static btaoptimisations.mesh.RotatedModel.BOTTOM_RIGHT;
import static btaoptimisations.mesh.RotatedModel.CENTRE;
import static btaoptimisations.mesh.RotatedModel.LEFT;
import static btaoptimisations.mesh.RotatedModel.RIGHT;
import static btaoptimisations.mesh.RotatedModel.TOP;
import static btaoptimisations.mesh.RotatedModel.TOP_LEFT;
import static btaoptimisations.mesh.RotatedModel.TOP_RIGHT;

import java.util.Arrays;
import net.minecraft.client.option.GameSettings;
import net.minecraft.core.block.BlockLogicLeavesBase;
import net.minecraft.core.util.helper.LightIndexHelper;

/**
 * The light of the four corners of a face, as {@code StaticBlockModelMojang.renderAttached} works it out. There are two
 * parts: the light level, of the sky and of torches, and the shade that blocks cast on the faces next to them.
 *
 * <p>Do not "simplify" the arithmetic. Floats added in another order round differently, and the result has to be the same
 * as in BTA.
 */
final class QuadLighting {
    private final SectionCells cells;

    /** The result, by corner in the order of the vertices: top left, bottom left, bottom right, top right. */
    final int[] shades = new int[4], lights = new int[4];

    /** The option for smooth lighting. */
    private boolean isSmooth;
    /** How much the leaves next to a face darken it. */
    private float leafShade;

    // The result of shadesAround().
    private float topLeft, topRight, bottomRight, bottomLeft;

    QuadLighting(SectionCells cells) {
        this.cells = cells;
    }

    /** Call this before each section. */
    void readOptions() {
        isSmooth = GameSettings.AMBIENT_OCCLUSION.value;
        leafShade = BlockLogicLeavesBase.enableTreeShadowing ? 0.8f : 0.0f;
    }

    /**
     * @param cell where the block is
     * @param emission how much light the block gives off
     * @param isModelSmooth whether the model wants smooth lighting
     */
    void light(RotatedModel.Quad quad, int cell, int emission, boolean isModelSmooth) {
        int[] around = quad.isOnSurface ? quad.inFront : quad.level;
        boolean hasShade = isSmooth && emission < 15;
        if (isSmooth && isModelSmooth && quad.isShaded) {
            lightsAround(around, cell, (byte) emission, quad.leastLight);
            if (hasShade) shadesAround(quad, cell);
            else topLeft = topRight = bottomRight = bottomLeft = 1.0f;
        } else {
            int centre = cell + around[CENTRE];
            Arrays.fill(lights, light(centre, (byte) emission, quad.leastLight));
            topLeft = topRight = bottomRight = bottomLeft = hasShade ? brightness(centre, quad.leastBrightness) : 1.0f;
        }
        // The corners of the quad need not be those of the block, so interpolate between those.
        float left = quad.left, right = quad.right;
        float upLeft = quad.top * topLeft + (1.0f - quad.top) * bottomLeft;
        float upRight = quad.top * topRight + (1.0f - quad.top) * bottomRight;
        float downLeft = quad.bottom * topLeft + (1.0f - quad.bottom) * bottomLeft;
        float downRight = quad.bottom * topRight + (1.0f - quad.bottom) * bottomRight;
        shades[0] = (int) ((left * upLeft + (1.0f - left) * upRight) * 255.0f) & 255;
        shades[1] = (int) ((left * downLeft + (1.0f - left) * downRight) * 255.0f) & 255;
        shades[2] = (int) ((right * downLeft + (1.0f - right) * downRight) * 255.0f) & 255;
        shades[3] = (int) ((right * upLeft + (1.0f - right) * upRight) * 255.0f) & 255;
    }

    // ---- Light. Each corner gets the average of the four cells that meet there. A solid cell counts as the centre.

    private void lightsAround(int[] around, int cell, byte emission, int least) {
        boolean isTopSolid = cells.isSolid(cell + around[TOP]), isBottomSolid = cells.isSolid(cell + around[BOTTOM]);
        boolean isLeftSolid = cells.isSolid(cell + around[LEFT]), isRightSolid = cells.isSolid(cell + around[RIGHT]);
        byte centre = light(cell + around[CENTRE], emission, least);
        byte top = isTopSolid ? centre : light(cell + around[TOP], emission, least);
        byte bottom = isBottomSolid ? centre : light(cell + around[BOTTOM], emission, least);
        byte left = isLeftSolid ? centre : light(cell + around[LEFT], emission, least);
        byte right = isRightSolid ? centre : light(cell + around[RIGHT], emission, least);
        // If both cells next to a corner are solid, the corner itself does not count.
        byte topLeft =
                isTopSolid && isLeftSolid ? left : lightOrCentre(cell + around[TOP_LEFT], centre, emission, least);
        byte bottomLeft = isBottomSolid && isLeftSolid
                ? left
                : lightOrCentre(cell + around[BOTTOM_LEFT], centre, emission, least);
        byte bottomRight = isBottomSolid && isRightSolid
                ? right
                : lightOrCentre(cell + around[BOTTOM_RIGHT], centre, emission, least);
        byte topRight =
                isTopSolid && isRightSolid ? right : lightOrCentre(cell + around[TOP_RIGHT], centre, emission, least);
        lights[0] = LightIndexHelper.avg(centre, left, top, topLeft);
        lights[1] = LightIndexHelper.avg(centre, left, bottom, bottomLeft);
        lights[2] = LightIndexHelper.avg(centre, right, bottom, bottomRight);
        lights[3] = LightIndexHelper.avg(centre, right, top, topRight);
    }

    private byte lightOrCentre(int cell, byte centre, byte emission, int least) {
        return cells.isSolid(cell) ? centre : light(cell, emission, least);
    }

    /** @param least the least light of torches, for parts of a model that glow */
    private byte light(int cell, byte emission, int least) {
        byte light = LightIndexHelper.max(cells.light[cell], emission);
        return LightIndexHelper.blockLightFromIndex(light) < least
                ? LightIndexHelper.setBlockLight(light, least)
                : light;
    }

    // ---- Shade.

    private void shadesAround(RotatedModel.Quad quad, int cell) {
        shadesAround(quad.inFront, cell, quad.leastBrightness);
        if (quad.isOnSurface) return;
        // The face is inside the block, so mix the shade in front of the block with the one level with it.
        float topLeft = this.topLeft, topRight = this.topRight;
        float bottomRight = this.bottomRight, bottomLeft = this.bottomLeft;
        shadesAround(quad.level, cell, quad.leastBrightness);
        float depth = quad.depth;
        this.topLeft = this.topLeft * depth + topLeft * (1.0f - depth);
        this.topRight = this.topRight * depth + topRight * (1.0f - depth);
        this.bottomRight = this.bottomRight * depth + bottomRight * (1.0f - depth);
        this.bottomLeft = this.bottomLeft * depth + bottomLeft * (1.0f - depth);
    }

    private void shadesAround(int[] around, int cell, float least) {
        boolean isTopSolid = cells.isSolid(cell + around[TOP]), isBottomSolid = cells.isSolid(cell + around[BOTTOM]);
        boolean isLeftSolid = cells.isSolid(cell + around[LEFT]), isRightSolid = cells.isSolid(cell + around[RIGHT]);
        float centre = brightness(cell + around[CENTRE], least);
        float left = brightness(cell + around[LEFT], least), right = brightness(cell + around[RIGHT], least);
        float top = brightness(cell + around[TOP], least), bottom = brightness(cell + around[BOTTOM], least);
        float cornerBottomLeft = isBottomSolid && isLeftSolid ? left : brightness(cell + around[BOTTOM_LEFT], least);
        float cornerTopLeft = isTopSolid && isLeftSolid ? left : brightness(cell + around[TOP_LEFT], least);
        float cornerBottomRight =
                isBottomSolid && isRightSolid ? right : brightness(cell + around[BOTTOM_RIGHT], least);
        float cornerTopRight = isTopSolid && isRightSolid ? right : brightness(cell + around[TOP_RIGHT], least);
        topLeft = (cornerTopLeft + left + top + centre) / 4.0f;
        topRight = (top + centre + cornerTopRight + right) / 4.0f;
        bottomRight = (centre + bottom + right + cornerBottomRight) / 4.0f;
        bottomLeft = (left + cornerBottomLeft + centre + bottom) / 4.0f;
    }

    /** {@code 1 - getAmbientOcclusionStrength} of the block there. */
    private float brightness(int cell, float least) {
        int bits = cells.bits[cell];
        if ((bits & (BlockFacts.DARKENS | BlockFacts.DARKENS_LIKE_LEAVES)) == 0) return 1.0f;
        return Math.max((bits & BlockFacts.DARKENS) != 0 ? 0.0f : 1.0f - leafShade, least);
    }
}
