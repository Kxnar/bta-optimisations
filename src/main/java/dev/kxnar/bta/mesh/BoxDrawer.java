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
 * Draws block models made of boxes, which most blocks have. {@code BoxModelMixin} sends BTA's calls of
 * {@code StaticBlockModelMojang.renderAttached} here. The vertices are the same to the last bit. This is faster because
 * {@link RotatedModel} has everything that never changes, and {@link SectionCells} has the blocks around.
 */
public final class BoxDrawer {
    private static final int VERTEX_BYTES = 28, QUAD_VERTICES = 6, QUAD_BYTES = QUAD_VERTICES * VERTEX_BYTES;

    private static final int WHITE = 0xffffff;

    private final SectionCells cells;
    private final TessellatorTerrainImpl out;
    private final QuadLighting lighting;

    /** The copy of the world that BTA's models are given. Null while no section is being built. */
    private WorldSource world;
    /** During the audit, a direct box draw asks the original model to render once without our shortcut. */
    private boolean comparing;
    /** The tessellator's translation. */
    private double shiftX, shiftZ;

    BoxDrawer(SectionCells cells, TessellatorTerrainImpl out) {
        this.cells = cells;
        this.out = out;
        lighting = new QuadLighting(cells);
    }

    /** Call this after {@link SectionCells#load}. */
    void start(WorldSource world, double shiftX, double shiftZ) {
        this.world = world;
        this.shiftX = shiftX;
        this.shiftZ = shiftZ;
        lighting.readOptions();
    }

    void stop() {
        world = null;
    }

    /** The calling thread's drawer, or null if BTA has to draw this block. */
    public static BoxDrawer forBlock(TessellatorGeneral out, WorldSource world, TilePosc pos) {
        var scratch = MeshScratch.current();
        if (scratch == null) return null;
        var drawer = scratch.mesher.boxes;
        return !drawer.comparing && drawer.world == world && drawer.out == out && drawer.canDraw(pos) ? drawer : null;
    }

    private boolean canDraw(TilePosc pos) {
        // A number from 0 to 15 only has bits in the lowest four, and a negative one has all the upper bits. So one
        // test is enough for all six borders.
        boolean isInSection = ((pos.x() - cells.x | pos.y() - cells.y | pos.z() - cells.z) & ~15) == 0;
        return isInSection && cells.hasKnownNeighbours(cells.cell(pos.x(), pos.y(), pos.z()));
    }

    /**
     * @param offsetX,offsetY,offsetZ how far the model is moved from its place, as with plants
     * @param hidesFaces whether to leave out faces that touch opaque blocks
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
        // Many quads of a model can depend on the same neighbour, so remember the answer. One bit per direction.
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

    /** For each class of models: the class whose {@code cullSide} runs. */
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
            // This one has special rules for the floor and ceiling of the world.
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
            // Keep the additions in BTA's order. Any other order rounds differently.
            float x = (float) (shiftX + (corners[corner * 3] + pos.x() + offsetX));
            float y = (float) (corners[corner * 3 + 1] + pos.y() + offsetY);
            float z = (float) (shiftZ + (corners[corner * 3 + 2] + pos.z() + offsetZ));
            int u = quad.textureBits[corner * 2], v = quad.textureBits[corner * 2 + 1];

            // The 28 bytes that TessellatorTerrainImpl.addVertex writes in 13 calls, here in three longs and an int. It
            // is fucking hideous, and it is the innermost loop of the whole mesh builder. The first byte is the lowest:
            //   first   x x x x   y y y y
            //   second  z z z z   r g b nx
            //   third   ny nz u u   u u v v
            //   last    v v shade light
            // "& 0xffffffffL" keeps a negative int from filling the upper half with ones when it becomes a long.
            long first = Float.floatToRawIntBits(x) & 0xffffffffL | (long) Float.floatToRawIntBits(y) << 32;
            long second = Float.floatToRawIntBits(z) & 0xffffffffL
                    | (colour >>> 16 & 255L) << 32
                    | (colour >>> 8 & 255L) << 40
                    | (colour & 255L) << 48
                    | (long) quad.normalX << 56;
            long third = quad.normalY | quad.normalZ << 8 | (u & 0xffffffffL) << 16 | (long) v << 48;
            int last = v >>> 16 | lighting.shades[corner] << 16 | lighting.lights[corner] << 24;

            // The triangles 0 1 2 and 0 2 3, so corners 0 and 2 are written twice.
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

    /** For the audit: the same as {@link #draw}, but fails if BTA would have drawn something else. */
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
        boolean isVisibleInGame;
        comparing = true;
        try {
            isVisibleInGame = original.getAsBoolean();
        } finally {
            comparing = false;
        }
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
