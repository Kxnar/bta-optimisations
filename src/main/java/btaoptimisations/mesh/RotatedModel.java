package btaoptimisations.mesh;

import static btaoptimisations.mesh.SectionCells.NEXT_Y;
import static btaoptimisations.mesh.SectionCells.NEXT_Z;

import java.util.ArrayList;
import net.minecraft.client.render.texture.stitcher.IconCoordinate;
import net.minecraft.core.util.helper.Direction;
import net.minecraft.core.util.helper.MathHelper;
import org.joml.Vector2f;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.useless.dragonfly.data.block.mojang.CompiledBlockModelMojangData.C_Element;
import org.useless.dragonfly.models.block.mojang.StaticBlockModelMojang;

/**
 * A block model made of boxes, turned in one of the ways that BTA can turn it. This has everything that {@code
 * StaticBlockModelMojang.renderAttached} works out again for each block although it never changes.
 */
public final class RotatedModel {
    /** Whether the model wants smooth lighting. */
    final boolean isSmooth;

    final Quad[] quads;

    private RotatedModel(boolean isSmooth, Quad[] quads) {
        this.isSmooth = isSmooth;
        this.quads = quads;
    }

    /** Returns null if only BTA's own code can draw this model. */
    static RotatedModel of(StaticBlockModelMojang model, Turn turn) {
        var data = ((BoxModel) model).btaopt$data();
        var quads = new ArrayList<Quad>();
        for (var box : data.elements) {
            for (int face = 0; face < box.faces; face++) {
                var texture = box.textures[face];
                // Another mod's class may return other coordinates each time.
                if (texture == null || texture.getClass() != IconCoordinate.class) return null;
                quads.add(new Quad(model, box, face, turn));
            }
        }
        return new RotatedModel(data.data.ambientOcclusion, quads.toArray(new Quad[0]));
    }

    /**
     * How a model is turned.
     *
     * @param x,y,z quarter turns around these axes, each from 0 to 3
     * @param keepsTexture whether the textures stay the way they are ("uvlock")
     */
    record Turn(int x, int y, int z, boolean keepsTexture) {
        // BTA has pi / 2 as a float for one and as a double for the other. Rounding shows, so keep it that way.

        Direction apply(Direction direction) {
            return direction.rotateX(x).rotateY(y).rotateZ(z);
        }

        Vector3f apply(Vector3fc vector) {
            var turned = new Vector3f(vector);
            if (x != 0) turned.rotateX((float) x * 1.5707964f);
            if (y != 0) turned.rotateY((float) y * 1.5707964f);
            if (z != 0) turned.rotateZ((float) z * 1.5707964f);
            return turned;
        }

        /** Around the middle of the block. */
        Vector3d applyToCorner(Vector3dc corner) {
            var turned = new Vector3d(corner);
            if (x == 0 && y == 0 && z == 0) return turned;
            return turned.sub(0.5, 0.5, 0.5)
                    .rotateX((double) x * 1.5707963267948966)
                    .rotateY((double) y * 1.5707963267948966)
                    .rotateZ((double) z * 1.5707963267948966)
                    .add(0.5, 0.5, 0.5);
        }
    }

    // ---- The cells around a face, as indices into Quad.inFront and Quad.level. The names are BTA's.

    static final int CENTRE = 0, TOP = 1, BOTTOM = 2, LEFT = 3, RIGHT = 4;
    static final int TOP_LEFT = 5, TOP_RIGHT = 6, BOTTOM_LEFT = 7, BOTTOM_RIGHT = 8;

    /** One side of a box. */
    static final class Quad {
        /** An opaque block in this direction hides the quad. Null if none can. */
        final Direction hiddenFrom;
        /** The step to that neighbour in {@link SectionCells}. */
        final int hiddenStep;
        /** Which colour of the block's {@code BlockColor} to use. Negative for none. */
        final int tint;

        // ---- For QuadLighting.

        final boolean isShaded;
        /** If so, it is lit by the cells in front of the block, and otherwise by those level with the block. */
        final boolean isOnSurface;
        /** The least block light, from 0 to 15, and the least brightness, from 0 to 1. Above 0 for parts that glow. */
        final int leastLight;

        final float leastBrightness;
        /** Steps to the nine cells around the face, in front of the block and level with it. */
        final int[] inFront, level;
        /** How far the face is inside the block, and where its edges are between those of the block. */
        final float depth, top, bottom, left, right;

        // ---- For the vertices.

        /** Four times x, y and z within the block. */
        final double[] corners = new double[12];
        /** Four times u and v, as the bits of floats. */
        final int[] textureBits = new int[8];
        /** One byte each. */
        final int normalX, normalY, normalZ;

        private Quad(StaticBlockModelMojang model, C_Element box, int face, Turn turn) {
            var side = box.directions[face];
            var edge = box.cullfaces[face];
            hiddenFrom = edge == null ? null : turn.apply(edge);
            hiddenStep = edge == null ? 0 : step(hiddenFrom, 1);
            tint = box.tintIndices[face];

            // A flipped box is inside out: its faces look inwards.
            boolean isFlipped = box.flip;
            switch (side) {
                case DOWN -> {
                    depth = isFlipped ? 1.0f - box.minY : box.minY;
                    top = box.maxZ;
                    bottom = box.minZ;
                    left = 1.0f - box.minX;
                    right = 1.0f - box.maxX;
                }
                case UP -> {
                    depth = isFlipped ? box.maxY : 1.0f - box.maxY;
                    top = box.maxZ;
                    bottom = box.minZ;
                    left = box.maxX;
                    right = box.minX;
                }
                case NORTH -> {
                    depth = isFlipped ? 1.0f - box.minZ : box.minZ;
                    top = 1.0f - box.minX;
                    bottom = 1.0f - box.maxX;
                    left = box.maxY;
                    right = box.minY;
                }
                case SOUTH -> {
                    depth = isFlipped ? box.maxZ : 1.0f - box.maxZ;
                    top = box.maxY;
                    bottom = box.minY;
                    left = 1.0f - box.minX;
                    right = 1.0f - box.maxX;
                }
                case WEST -> {
                    depth = isFlipped ? 1.0f - box.maxX : box.minX;
                    top = box.maxZ;
                    bottom = box.minZ;
                    left = box.maxY;
                    right = box.minY;
                }
                default -> {
                    depth = isFlipped ? box.minX : 1.0f - box.maxX;
                    top = box.maxZ;
                    bottom = box.minZ;
                    left = 1.0f - box.minY;
                    right = 1.0f - box.maxY;
                }
            }
            var boxTurn = box.sourceElement.rotation;
            boolean isUpright = boxTurn == null || boxTurn.angle % 90.0f == 0.0f;
            float onePixel = 0.0625f;
            isOnSurface = depth <= onePixel && isUpright;
            isShaded = box.shade;
            leastLight = box.lightEmission;
            leastBrightness = (float) box.lightEmission / 15.0f;

            var up = turn.apply(box.faceUps[face]);
            var towardsLeft = turn.apply(box.faceLefts[face]);
            var direction = turn.apply(side);
            inFront = cellsAround(direction, isFlipped ? -1 : 1, up, towardsLeft);
            level = cellsAround(direction, 0, up, towardsLeft);

            var normal = isShaded ? turn.apply(box.faceNormals[face]) : new Vector3f(0, 1, 0);
            normalX = (byte) (normal.x() * 127.0f) & 255;
            normalY = (byte) (normal.y() * 127.0f) & 255;
            normalZ = (byte) (normal.z() * 127.0f) & 255;

            var texture = box.textures[face];
            for (int corner = 0; corner < 4; corner++) {
                var position = turn.applyToCorner(box.vertexPoses[face * 4 + corner]);
                corners[corner * 3] = position.x();
                corners[corner * 3 + 1] = position.y();
                corners[corner * 3 + 2] = position.z();
                var uv = box.vertexUvs[face * 4 + corner];
                if (turn.keepsTexture) uv = model.rotateUV(uv, turn.x, turn.y, turn.z, side, new Vector2f());
                textureBits[corner * 2] = Float.floatToRawIntBits((float) texture.getSubIconU(uv.x()));
                textureBits[corner * 2 + 1] = Float.floatToRawIntBits((float) texture.getSubIconV(uv.y()));
            }
        }

        private static int step(Direction direction, int distance) {
            return step(distance * direction.offsetX(), distance * direction.offsetY(), distance * direction.offsetZ());
        }

        /** BTA never looks further than one cell. */
        private static int step(int x, int y, int z) {
            return MathHelper.clamp(x, -1, 1)
                    + MathHelper.clamp(y, -1, 1) * NEXT_Y
                    + MathHelper.clamp(z, -1, 1) * NEXT_Z;
        }

        private static int[] cellsAround(Direction direction, int distance, Vector3f up, Vector3f left) {
            // In the order CENTRE, TOP, BOTTOM, LEFT, RIGHT, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT.
            int[] ups = {0, 1, -1, 0, 0, 1, 1, -1, -1};
            int[] lefts = {0, 0, 0, 1, -1, 1, -1, 1, -1};
            int[] cells = new int[9];
            for (int i = 0; i < cells.length; i++) {
                cells[i] = step(
                        distance * direction.offsetX() + ups[i] * Math.round(up.x()) + lefts[i] * Math.round(left.x()),
                        distance * direction.offsetY() + ups[i] * Math.round(up.y()) + lefts[i] * Math.round(left.y()),
                        distance * direction.offsetZ() + ups[i] * Math.round(up.z()) + lefts[i] * Math.round(left.z()));
            }
            return cells;
        }
    }
}
