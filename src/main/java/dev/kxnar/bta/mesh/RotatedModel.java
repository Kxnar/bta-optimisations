package dev.kxnar.bta.mesh;

import static dev.kxnar.bta.mesh.PaddedSection.*;

import java.util.ArrayList;
import net.minecraft.client.render.texture.stitcher.IconCoordinate;
import net.minecraft.core.util.helper.Direction;
import net.minecraft.core.util.helper.MathHelper;
import org.joml.Vector2f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.useless.dragonfly.data.block.mojang.CompiledBlockModelMojangData;
import org.useless.dragonfly.models.block.mojang.StaticBlockModelMojang;

/**
 * A StaticBlockModelMojang in one rotation, with every step of BTA's
 * renderAttached done that does not depend on the world around the block.
 */
final class RotatedModel {
    /** Neighbours of a face in the padded section, in the order BTA names them. */
    static final int CENTRE = 0,
            TOP = 1,
            BOTTOM = 2,
            LEFT = 3,
            RIGHT = 4,
            TOP_LEFT = 5,
            TOP_RIGHT = 6,
            BOTTOM_LEFT = 7,
            BOTTOM_RIGHT = 8;

    static final class Quad {
        /** Direction to test for culling, or null, and its step in the padded section. */
        Direction cull;

        int cullStep, tint;
        /** Lit from the cells in front of the face instead of from the block's own cell. */
        boolean full, shaded;
        /** Light level and brightness that the element gives off by itself. */
        int glow;

        float least;
        /** Cells in front of the face, and cells level with the block. */
        final int[] front = new int[9], level = new int[9];
        /** Where the corners lie within the face, which decides how shade is mixed. */
        float depth, top, bottom, left, right;

        final double[] at = new double[12];
        final int[] uv = new int[8];
        int normalX, normalYZ;
    }

    final boolean ambient, tinted;
    final Quad[] quads;

    private RotatedModel(boolean ambient, boolean tinted, Quad[] quads) {
        this.ambient = ambient;
        this.tinted = tinted;
        this.quads = quads;
    }

    static RotatedModel none() {
        return new RotatedModel(false, false, new Quad[0]);
    }

    private static int step(int x, int y, int z) {
        return MathHelper.clamp(x, -1, 1) + MathHelper.clamp(y, -1, 1) * Y + MathHelper.clamp(z, -1, 1) * Z;
    }

    private static void ring(int[] out, int dx, int dy, int dz, int[] up, int[] left) {
        for (int i = 0; i < 9; i++) {
            int u = i == TOP || i == TOP_LEFT || i == TOP_RIGHT
                    ? 1
                    : i == BOTTOM || i == BOTTOM_LEFT || i == BOTTOM_RIGHT ? -1 : 0;
            int l = i == LEFT || i == TOP_LEFT || i == BOTTOM_LEFT
                    ? 1
                    : i == RIGHT || i == TOP_RIGHT || i == BOTTOM_RIGHT ? -1 : 0;
            out[i] = step(dx + u * up[0] + l * left[0], dy + u * up[1] + l * left[1], dz + u * up[2] + l * left[2]);
        }
    }

    private static Vector3f turn(Vector3fc from, int rx, int ry, int rz) {
        var v = new Vector3f(from);
        if (rx != 0) v.rotateX((float) rx * 1.5707964f);
        if (ry != 0) v.rotateY((float) ry * 1.5707964f);
        if (rz != 0) v.rotateZ((float) rz * 1.5707964f);
        return v;
    }

    private static int[] round(Vector3f v) {
        return new int[] {Math.round(v.x()), Math.round(v.y()), Math.round(v.z())};
    }

    /** Null if the model has parts that BTA's own code has to draw. */
    static RotatedModel of(
            StaticBlockModelMojang owner, CompiledBlockModelMojangData data, int rx, int ry, int rz, boolean lock) {
        var quads = new ArrayList<Quad>();
        boolean tinted = false;
        for (var e : data.elements) {
            var turned = e.sourceElement.rotation;
            for (int f = 0; f < e.faces; f++) {
                var q = new Quad();
                var icon = e.textures[f];
                if (icon == null || icon.getClass() != IconCoordinate.class) return null;
                if (e.cullfaces[f] != null) {
                    q.cull = e.cullfaces[f].rotateX(rx).rotateY(ry).rotateZ(rz);
                    q.cullStep = step(q.cull.offsetX(), q.cull.offsetY(), q.cull.offsetZ());
                }
                var direction = e.directions[f].rotateX(rx).rotateY(ry).rotateZ(rz);
                int[] up = round(turn(e.faceUps[f], rx, ry, rz)), left = round(turn(e.faceLefts[f], rx, ry, rz));
                corners(q, e, e.directions[f]);
                q.glow = e.lightEmission;
                q.least = (float) e.lightEmission / 15.0f;
                q.shaded = e.shade;
                q.full = q.depth <= 0.0625f && (turned == null || turned.angle % 90.0f == 0.0f);
                q.tint = e.tintIndices[f];
                tinted |= q.tint >= 0;
                int s = e.flip ? -1 : 1;
                ring(q.front, s * direction.offsetX(), s * direction.offsetY(), s * direction.offsetZ(), up, left);
                ring(q.level, 0, 0, 0, up, left);
                var n = e.shade ? turn(e.faceNormals[f], rx, ry, rz) : new Vector3f(0, 1, 0);
                q.normalX = (byte) (n.x() * 127.0f) & 255;
                q.normalYZ = (byte) (n.y() * 127.0f) & 255 | ((byte) (n.z() * 127.0f) & 255) << 8;
                for (int c = 0; c < 4; c++) {
                    var p = new Vector3d(e.vertexPoses[f * 4 + c]);
                    if ((rx | ry | rz) != 0)
                        p.sub(0.5, 0.5, 0.5)
                                .rotateX((double) rx * 1.5707963267948966)
                                .rotateY((double) ry * 1.5707963267948966)
                                .rotateZ((double) rz * 1.5707963267948966)
                                .add(0.5, 0.5, 0.5);
                    q.at[c * 3] = p.x();
                    q.at[c * 3 + 1] = p.y();
                    q.at[c * 3 + 2] = p.z();
                    var t = e.vertexUvs[f * 4 + c];
                    if (lock) t = owner.rotateUV(t, rx, ry, rz, e.directions[f], new Vector2f());
                    q.uv[c * 2] = Float.floatToRawIntBits((float) icon.getSubIconU(t.x()));
                    q.uv[c * 2 + 1] = Float.floatToRawIntBits((float) icon.getSubIconV(t.y()));
                }
                quads.add(q);
            }
        }
        return new RotatedModel(data.data.ambientOcclusion, tinted, quads.toArray(new Quad[0]));
    }

    /** The table in renderAttached. A flipped element is inside out, which only moves its depth. */
    private static void corners(Quad q, CompiledBlockModelMojangData.C_Element e, Direction d) {
        q.top = e.maxZ;
        q.bottom = e.minZ;
        switch (d) {
            case DOWN -> {
                q.depth = e.flip ? 1.0f - e.minY : 0.0f + e.minY;
                q.left = 1.0f - e.minX;
                q.right = 1.0f - e.maxX;
            }
            case UP -> {
                q.depth = e.flip ? 0.0f + e.maxY : 1.0f - e.maxY;
                q.left = e.maxX;
                q.right = e.minX;
            }
            case NORTH -> {
                q.depth = e.flip ? 1.0f - e.minZ : 0.0f + e.minZ;
                q.top = 1.0f - e.minX;
                q.bottom = 1.0f - e.maxX;
                q.left = e.maxY;
                q.right = e.minY;
            }
            case SOUTH -> {
                q.depth = e.flip ? 0.0f + e.maxZ : 1.0f - e.maxZ;
                q.top = e.maxY;
                q.bottom = e.minY;
                q.left = 1.0f - e.minX;
                q.right = 1.0f - e.maxX;
            }
            case WEST -> {
                q.depth = e.flip ? 1.0f - e.maxX : 0.0f + e.minX;
                q.left = e.maxY;
                q.right = e.minY;
            }
            default -> {
                q.depth = e.flip ? 0.0f + e.minX : 1.0f - e.maxX;
                q.left = 1.0f - e.minY;
                q.right = 1.0f - e.maxY;
            }
        }
    }
}
