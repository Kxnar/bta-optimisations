package dev.kxnar.bta.mesh;

import dev.kxnar.bta.startup.Audit;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.option.enums.LeavesQuality;
import net.minecraft.client.render.block.color.BlockColor;
import net.minecraft.client.render.block.color.BlockColorDispatcher;
import net.minecraft.client.render.block.model.generic.BlockModelGeneric;
import net.minecraft.client.render.block.model.generic.BlockModelGenericCullBounderies;
import net.minecraft.client.render.block.model.generic.BlockModelGenericLeaves;
import net.minecraft.client.render.tessellator.TessellatorGeneral;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import net.minecraft.core.util.helper.Direction;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.pos.TilePosc;

/**
 * Draws models made of boxes, which most blocks have, into the mesh of a section. BTA calls {@code
 * StaticBlockModelMojang.renderAttached} for them, and {@code BoxModelMixin} sends those calls here. The vertices are
 * the same to the last bit, but come out much faster: {@link RotatedModel} has the numbers that never change, and
 * {@link SectionCells} has the blocks around.
 */
public final class BoxDrawer {
    /** What we write for a quad: two triangles, so six vertices. */
    private static final int VERTEX_BYTES = 28, QUAD_VERTICES = 6, QUAD_BYTES = QUAD_VERTICES * VERTEX_BYTES;

    private static final int WHITE = 0xffffff;

    private final SectionCells cells;
    private final TessellatorTerrainImpl out;
    private final QuadLighting lighting;

    /** What BTA's models get as the world while a section is being built. Null at other times. */
    private WorldSource world;
    /** The translation of the tessellator. */
    private double shiftX, shiftZ;

    BoxDrawer(SectionCells cells, TessellatorTerrainImpl out) {
        this.cells = cells;
        this.out = out;
        lighting = new QuadLighting(cells);
    }

    /** The section is that in the cells. */
    void start(WorldSource world, double shiftX, double shiftZ) {
        this.world = world;
        this.shiftX = shiftX;
        this.shiftZ = shiftZ;
        lighting.readOptions();
    }

    void stop() {
        world = null;
    }

    /** The one that can draw this block, or null if BTA has to do it. */
    public static BoxDrawer forBlock(TessellatorGeneral out, WorldSource world, TilePosc pos) {
        var scratch = MeshScratch.current();
        if (scratch == null) return null;
        var drawer = scratch.mesher.boxes;
        return drawer.world == world && drawer.out == out && drawer.canDraw(pos) ? drawer : null;
    }

    private boolean canDraw(TilePosc pos) {
        return ((pos.x() - cells.x | pos.y() - cells.y | pos.z() - cells.z) & ~15) == 0
                && cells.hasKnownNeighbours(cells.cell(pos.x(), pos.y(), pos.z()));
    }

    /**
     * @param offsetX,offsetY,offsetZ how far the model is from its place, for plants and the like
     * @param hidesFaces whether to leave out the faces that are behind other blocks
     * @return whether there was anything to draw
     */
    public boolean draw(
            BlockModelGeneric<?> source,
            RotatedModel model,
            TilePosc pos,
            double offsetX,
            double offsetY,
            double offsetZ,
            boolean hidesFaces) {
        var block = source.block;
        int cell = cells.cell(pos.x(), pos.y(), pos.z());
        out.data.resizeIfNeeded(model.quads.length * QUAD_BYTES);
        var buffer = out.data.getBuffer();
        int drawn = 0;
        // Many quads of a model can be hidden by the same neighbour. One bit for each direction.
        int asked = 0, hidden = 0;
        BlockColor colours = null;
        int tint = -1, tintColour = WHITE;
        for (var quad : model.quads) {
            if (hidesFaces && quad.hiddenFrom != null) {
                int bit = 1 << quad.hiddenFrom.id;
                if ((asked & bit) == 0) {
                    asked |= bit;
                    if (isHidden(source, pos, cell + quad.hiddenStep, quad.hiddenFrom)) hidden |= bit;
                }
                if ((hidden & bit) != 0) continue;
            }
            if (quad.tint >= 0 && quad.tint != tint) {
                if (colours == null)
                    colours = BlockColorDispatcher.getInstance().getDispatch(block);
                tint = quad.tint;
                tintColour = colours.getWorldColor(world, pos, tint);
            }
            lighting.light(quad, cell, block.emission, model.isSmooth);
            write(buffer, quad, pos, offsetX, offsetY, offsetZ, quad.tint >= 0 ? tintColour : WHITE);
            drawn++;
        }
        out.data.vertexCount += drawn * QUAD_VERTICES;
        return drawn != 0;
    }

    // ---- Hidden faces.

    /** Whose {@code cullSide} a class of models has. */
    private static final ClassValue<Class<?>> CULL_SIDE = new ClassValue<>() {
        @Override
        protected Class<?> computeValue(Class<?> model) {
            try {
                return model.getMethod("cullSide", WorldSource.class, TilePosc.class, Direction.class)
                        .getDeclaringClass();
            } catch (NoSuchMethodException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    };

    /** {@code BlockModelGeneric.cullSide} and what BTA's subclasses make of it. */
    private boolean isHidden(BlockModelGeneric<?> source, TilePosc pos, int neighbour, Direction direction) {
        var rule = CULL_SIDE.get(source.getClass());
        boolean isBehindItself = source.forceCullSelf;
        if (rule == BlockModelGenericLeaves.class) {
            isBehindItself |= GameSettings.LEAVES_QUALITY.value != LeavesQuality.FANCY;
        } else if (rule == BlockModelGenericCullBounderies.class) {
            // It has more to say about the floor and the ceiling of the world.
            if (direction.offsetY() != 0) return source.cullSide(world, pos, direction);
        } else if (rule != BlockModelGeneric.class) {
            return source.cullSide(world, pos, direction);
        }
        return cells.isOpaque(neighbour) || isBehindItself && cells.ids[neighbour] == source.block.id();
    }

    // ---- Vertices.

    private void write(
            ByteBuffer buffer,
            RotatedModel.Quad quad,
            TilePosc pos,
            double offsetX,
            double offsetY,
            double offsetZ,
            int colour) {
        int start = buffer.position();
        double[] corners = quad.corners;
        for (int corner = 0; corner < 4; corner++) {
            // The additions are in BTA's order, or some of the results would be different.
            float x = (float) (shiftX + (corners[corner * 3] + pos.x() + offsetX));
            float y = (float) (corners[corner * 3 + 1] + pos.y() + offsetY);
            float z = (float) (shiftZ + (corners[corner * 3 + 2] + pos.z() + offsetZ));
            int u = quad.textureBits[corner * 2], v = quad.textureBits[corner * 2 + 1];

            // TessellatorTerrainImpl.addVertex puts one after the other: x, y and z as floats, red, green, blue and
            // the normal as bytes, u and v as floats, and shade and light as bytes. Here are the same 28 bytes in
            // three longs and an int.
            long first = Float.floatToRawIntBits(x) & 0xffffffffL | (long) Float.floatToRawIntBits(y) << 32;
            long second = Float.floatToRawIntBits(z) & 0xffffffffL
                    | (colour >>> 16 & 255L) << 32
                    | (colour >>> 8 & 255L) << 40
                    | (colour & 255L) << 48
                    | (long) quad.normalX << 56;
            long third = quad.normalY | quad.normalZ << 8 | (u & 0xffffffffL) << 16 | (long) v << 48;
            int last = v >>> 16 | lighting.shades[corner] << 16 | lighting.lights[corner] << 24;

            // The triangles are 0 1 2 and 0 2 3.
            switch (corner) {
                case 0 -> {
                    putVertex(buffer, start, 0, first, second, third, last);
                    putVertex(buffer, start, 3, first, second, third, last);
                }
                case 1 -> putVertex(buffer, start, 1, first, second, third, last);
                case 2 -> {
                    putVertex(buffer, start, 2, first, second, third, last);
                    putVertex(buffer, start, 4, first, second, third, last);
                }
                default -> putVertex(buffer, start, 5, first, second, third, last);
            }
        }
        buffer.position(start + QUAD_BYTES);
    }

    private static void putVertex(
            ByteBuffer buffer, int start, int vertex, long first, long second, long third, int last) {
        int at = start + vertex * VERTEX_BYTES;
        buffer.putLong(at, first);
        buffer.putLong(at + 8, second);
        buffer.putLong(at + 16, third);
        buffer.putInt(at + 24, last);
    }

    // ---- For the option audit.

    /** The same as {@link #draw}, but fails if BTA would have drawn something else. */
    public boolean drawAndCompare(
            BlockModelGeneric<?> source,
            RotatedModel model,
            TilePosc pos,
            double offsetX,
            double offsetY,
            double offsetZ,
            boolean hidesFaces,
            BooleanSupplier original) {
        int start = out.data.getBuffer().position();
        boolean isVisible = draw(source, model, pos, offsetX, offsetY, offsetZ, hidesFaces);
        byte[] ours = bytesFrom(start);
        out.data.getBuffer().position(start);
        out.data.vertexCount = start / VERTEX_BYTES;
        boolean isVisibleInGame = original.getAsBoolean();
        int difference = Arrays.mismatch(ours, bytesFrom(start));
        if (difference >= 0 || isVisible != isVisibleInGame)
            throw new AssertionError("the model of " + source.block + " at " + pos + " is wrong from byte " + difference
                    + " of " + ours.length);
        Audit.check("models of blocks", true);
        return isVisible;
    }

    private byte[] bytesFrom(int start) {
        byte[] bytes = new byte[out.data.getBuffer().position() - start];
        out.data.getBuffer().get(start, bytes);
        return bytes;
    }
}
