package dev.kxnar.bta.mesh;

import static dev.kxnar.bta.mesh.PaddedSection.*;

import dev.kxnar.bta.world.BlockCells;
import java.nio.ByteBuffer;
import java.util.Arrays;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.option.enums.LeavesQuality;
import net.minecraft.client.render.block.color.BlockColor;
import net.minecraft.client.render.block.color.BlockColorDispatcher;
import net.minecraft.client.render.block.model.generic.BlockModelGeneric;
import net.minecraft.client.render.block.model.generic.BlockModelGenericCullBounderies;
import net.minecraft.client.render.block.model.generic.BlockModelGenericLeaves;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.BlockLogicLeavesBase;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.util.helper.Direction;
import net.minecraft.core.util.helper.LightIndexHelper;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkCache;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;

/**
 * The padded 18x18x18 copy of one section and the fast paths over it: buried
 * blocks, plain cubes and unit-cube models. Keeps BTA's block order and exact
 * vertices. Any neighbour that is neither air nor an ordinary opaque block sends
 * the face back through BTA's model code. Each thread has its own instance.
 */
public final class SectionQuadBuilder {
    private static final short[] EMPTY = new short[4096];
    private static final byte[] DARK = new byte[4096];

    // 0 = AIR or air-like (Block.class, non-solid, zero AO, non-emissive), 1 = Cubes.opaque (Block.class), 2 = OTHER
    private final byte[] kind = new byte[SIZE];
    private final byte[] lights = new byte[SIZE];
    private final short[] rawIds = new short[SIZE];
    /** 256 plus the result of interior(), or 0 while nobody has asked. */
    private final short[] interiors = new short[SIZE];

    private boolean lit;
    private final short[] tiles = new short[4096];
    private final TilePos cursor = new TilePos();
    private ChunkCache activeWorld;
    private CubeModels.Cache cache;
    private int baseX, baseY, baseZ, originX, originY, originZ;
    private boolean active, ao;

    // Facts about the centre, filled by load().
    int tileCount;
    /** Bit 0 and 1: BTA's render passes that have something to draw. */
    int passes;

    boolean cubes, foreign;
    private boolean blank;
    private final SectionOpenings.Search search = new SectionOpenings.Search();
    /** Air or stone is not what BTA ships, so nothing here can be assumed. */
    private boolean unknown;
    /** Some block here is not covered by Cubes.Cache.traits. */
    private boolean mysteries;

    private float leafShade;
    private double shiftX, shiftZ;

    // Only for all-cube sections.
    private final byte[] cells = new byte[SIZE], palette = new byte[BlockCells.ID_COUNT];
    private final int[] filled = new int[Z * Z], ids = new int[256];
    private final Shape[] shapes = new Shape[256];
    private int shapeCount;

    public static SectionQuadBuilder current() {
        MeshScratch scratch = MeshScratch.current();
        if (scratch == null) return null;
        SectionQuadBuilder builder = scratch.mesher.emitter;
        return builder.active ? builder : null;
    }

    void bind(ChunkCache world) {
        activeWorld = world;
        active = world != null && !unknown;
    }

    short[] tiles() {
        return tileCount == 0 ? null : Arrays.copyOf(tiles, tileCount);
    }

    /** Copy the section and its border. False if there is nothing to draw. */
    boolean load(Chunk[] near, int x, int y, int z) {
        active = false;
        tileCount = passes = 0;
        foreign = false;
        ChunkSection center = near[4].getSection(y >> 4);
        short[] source = center.blocks;
        blank = source == null;
        if (blank) return false;
        CubeModels.Cache c = CubeModels.cache();
        // Unusual air or stone models would break every shortcut below.
        foreign = unknown = !c.ready(CubeModels.epoch());
        cache = c;
        if (lit) Arrays.fill(interiors, (short) 0);
        lit = false;
        baseX = x;
        baseY = y;
        baseZ = z;
        originX = x & 511;
        originY = y;
        originZ = z & 511;
        shiftX = -((x >> 9) << 9);
        shiftZ = -((z >> 9) << 9);
        ao = GameSettings.AMBIENT_OCCLUSION.value;
        leafShade = BlockLogicLeavesBase.enableTreeShadowing ? 0.8f : 0.0f;
        byte[] kt = c.kind, lt = c.layer, ft = c.flags;
        boolean any = false, cubesOnly = true;
        // Most blocks repeat the one before, which has nothing new to say.
        int last = 0;
        byte lastKind = 0;
        for (int ly = 0; ly < 16; ly++)
            for (int lz = 0; lz < 16; lz++) {
                int src = ly << 8 | lz << 4, dest = (ly + 1) * Y + (lz + 1) * Z + 1;
                for (int k = 0; k < 16; k++) {
                    int id = source[src + k] & BlockCells.ID_MASK;
                    rawIds[dest + k] = (short) id;
                    if (id == last) {
                        kind[dest + k] = lastKind;
                        continue;
                    }
                    if (id == 0) {
                        kind[dest + k] = 0;
                        last = lastKind = 0;
                        continue;
                    }
                    byte ck = kt[id];
                    if (ck == 0) ck = c.classify(id);
                    kind[dest + k] = kindOf(ck);
                    // Every tile has to be listed.
                    if ((ft[id] & CubeModels.Cache.TILE) == 0) {
                        last = id;
                        lastKind = kind[dest + k];
                    }
                    if (ck != CubeModels.Cache.CUBE) cubesOnly = false;
                    int f = ft[id];
                    if (f != 0) {
                        if ((f & CubeModels.Cache.TILE) != 0) {
                            if (id != 0) tiles[tileCount++] = (short) (src + k);
                            cubesOnly = false;
                        }
                        if ((f & CubeModels.Cache.FOREIGN) != 0) foreign = true;
                        if ((f & CubeModels.Cache.HOLLOW) != 0) continue;
                    }
                    any = true;
                    if (lt[id] <= 2) passes |= lt[id];
                }
            }
        cubes = cubesOnly;
        mysteries = c.mysteries;
        if (!any || passes == 0) return false;
        int cy = y >> 4, i = 0;
        for (int dz = -1; dz <= 1; dz++)
            for (int dx = -1; dx <= 1; dx++) {
                Chunk chunk = near[i++];
                for (int dy = -1; dy <= 1; dy++) {
                    if (((cy + dy) & ~15) != 0) continue;
                    ChunkSection part = chunk.getSection(cy + dy);
                    short[] blocks = part.blocks == null ? EMPTY : part.blocks;
                    byte[] light = part.lightData == null ? DARK : part.lightData;
                    if ((dx | dy | dz) == 0) {
                        for (int ly = 0; ly < 16; ly++)
                            for (int lz = 0; lz < 16; lz++)
                                System.arraycopy(light, ly << 8 | lz << 4, lights, (ly + 1) * Y + (lz + 1) * Z + 1, 16);
                        continue;
                    }
                    int length = dx == 0 ? 16 : 1, u = dx < 0 ? 0 : dx == 0 ? 1 : 17;
                    for (int v = dy < 0 ? 0 : dy == 0 ? 1 : 17, ny = dy == 0 ? 17 : v + 1; v < ny; v++) {
                        for (int w = dz < 0 ? 0 : dz == 0 ? 1 : 17, nz = dz == 0 ? 17 : w + 1; w < nz; w++) {
                            int src = BlockCells.index(u - 1, v - 1, w - 1);
                            int dest = v * Y + w * Z + u;
                            for (int k = 0; k < length; k++) {
                                lights[dest + k] = light[src + k];
                                int id = blocks[src + k] & BlockCells.ID_MASK;
                                rawIds[dest + k] = (short) id;
                                if (id == 0) kind[dest + k] = 0;
                                else {
                                    byte ck = kt[id];
                                    if (ck == 0) ck = c.classify(id);
                                    kind[dest + k] = kindOf(ck);
                                }
                            }
                        }
                    }
                }
            }
        if (cy == 0) outside(0, Y);
        if (cy == 15) outside(17 * Y, 16 * Y);
        return true;
    }

    /** Valid after load(), whatever it returned. */
    long openings() {
        if (blank || unknown) return SectionOpenings.ALL;
        int solid = 0;
        for (int row = 0; row < 256; row++) {
            int base = ((row >> 4) + 1) * Y + ((row & 15) + 1) * Z + 1, bits = 0;
            for (int k = 0; k < 16; k++) if (kind[base + k] != 1) bits |= 1 << k;
            search.clear[row] = bits;
            solid += 16 - Integer.bitCount(bits);
        }
        return search.run(solid);
    }

    private static byte kindOf(byte cached) {
        return cached <= CubeModels.Cache.OPAQUE_BASE ? 1 : cached == CubeModels.Cache.AIR_LIKE ? (byte) 0 : (byte) 2;
    }

    // Above and below the world BTA reads air, and takes the brightest of the
    // default light and the light of the six cells around it.
    private void outside(int layer, int inside) {
        for (int i = 0; i < Y; i++) {
            kind[layer + i] = 0;
            rawIds[layer + i] = 0;
            lights[layer + i] = LightIndexHelper.max(LightLayer.DEFAULT_LIGHT_INDEX, lights[inside + i]);
        }
    }

    /** The whole section as shared unit-cube faces, or null if any visible neighbour needs a model. */
    PaddedSection section() {
        if (!cubes || foreign) return null;
        for (int i = 1; i <= shapeCount; i++) palette[ids[i]] = 0;
        shapeCount = 0;
        for (int p = 0; p < SIZE; p++) {
            int id = rawIds[p];
            if (id == 0) {
                cells[p] = 0;
                continue;
            }
            byte slot = palette[id];
            if (slot == 0) {
                byte k = cache.kind[id];
                if (k != CubeModels.Cache.CUBE) {
                    if (kind[p] == 2) return null;
                    // An opaque block of another shape only hides faces here.
                    cells[p] = kind[p];
                    continue;
                }
                if (shapeCount == 255) return null;
                ids[++shapeCount] = id;
                shapes[shapeCount] = cache.shapes[id];
                palette[id] = slot = (byte) shapeCount;
            }
            cells[p] = slot;
        }
        if (shapeCount == 0) return null;
        return new PaddedSection(
                baseX,
                baseY,
                baseZ,
                ao,
                cells,
                lights,
                null,
                null,
                null,
                Arrays.copyOf(shapes, shapeCount + 1),
                filled);
    }

    /** Fast padded-section lookup for BlockModelGeneric.cullSide (-1 = fallback, 0 = false, 1 = true). */
    public int cullSide(WorldSource world, TilePosc pos, Direction dir, boolean forceCullSelf, int selfId) {
        if (!active || world != activeWorld || dir == null) return -1;
        int rx = pos.x() + dir.offsetX() - baseX + 1;
        int ry = pos.y() + dir.offsetY() - baseY + 1;
        int rz = pos.z() + dir.offsetZ() - baseZ + 1;
        if (rx < 0 || rx >= 18 || ry < 0 || ry >= 18 || rz < 0 || rz >= 18) return -1;
        int idx = ry * Y + rz * Z + rx;
        if (forceCullSelf && selfId >= 0 && rawIds[idx] == selfId) return 1;
        int k = kind[idx];
        return k == 2 ? -1 : k;
    }

    // ---- StaticBlockModelMojang.renderAttached for every element, rotation and offset.

    /** What cullSide in this class depends on. */
    private static final byte ASK = 0, PLAIN = 1, BOUNDED = 2, LEAVES = 3;

    private static final ClassValue<Byte> CULLING = new ClassValue<>() {
        @Override
        protected Byte computeValue(Class<?> type) {
            try {
                Class<?> owner = type.getMethod("cullSide", WorldSource.class, TilePosc.class, Direction.class)
                        .getDeclaringClass();
                return owner == BlockModelGeneric.class
                        ? PLAIN
                        : owner == BlockModelGenericCullBounderies.class
                                ? BOUNDED
                                : owner == BlockModelGenericLeaves.class ? LEAVES : ASK;
            } catch (ReflectiveOperationException unsupported) {
                return ASK;
            }
        }
    };

    private byte rule;
    private boolean self;
    private int selfId;
    private final int[] shades = new int[4], glows = new int[4];
    private final float[] corners = new float[4];
    private final TilePos inside = new TilePos();
    /** Set while BTA draws the same model again for comparison. */
    boolean checking;

    /** Whether the renderer can use {@link #model}. */
    public boolean draws(WorldSource world, TilePosc pos) {
        return active
                && !checking
                && world == activeWorld
                && ((pos.x() - baseX | pos.y() - baseY | pos.z() - baseZ) & ~15) == 0;
    }

    /** 0 = nothing visible, 1 = drawn, -1 = BTA has to draw this one. */
    int model(
            BlockModelGeneric<?> source,
            RotatedModel model,
            WorldSource world,
            TilePosc pos,
            double x,
            double y,
            double z,
            boolean cull,
            TessellatorTerrainImpl out) {
        int p = (pos.y() - baseY + 1) * Y + (pos.z() - baseZ + 1) * Z + pos.x() - baseX + 1;
        Block<?> block = source.block;
        if (mysteries && strange(p)) return -1;
        rule = CULLING.get(source.getClass());
        selfId = block.id();
        self = source.forceCullSelf || rule == LEAVES && GameSettings.LEAVES_QUALITY.value != LeavesQuality.FANCY;
        if (self && Blocks.getBlock(selfId) != block) rule = ASK;
        var quads = model.quads;
        out.data.resizeIfNeeded(quads.length * 168);
        ByteBuffer dst = out.data.getBuffer();
        int hidden = 0, open = 0, drawn = 0, lastTint = -1;
        long rgb = 0xffffff;
        BlockColor colours = null;
        boolean ambient = ao && model.ambient;
        for (var quad : quads) {
            if (cull && quad.cull != null) {
                int bit = 1 << quad.cull.id;
                if ((hidden & bit) != 0) continue;
                if ((open & bit) == 0) {
                    if (covered(source, world, pos, p + quad.cullStep, quad.cull)) {
                        hidden |= bit;
                        continue;
                    }
                    open |= bit;
                }
            }
            long tint = 0xffffff;
            if (quad.tint >= 0) {
                if (quad.tint != lastTint) {
                    if (colours == null)
                        colours = BlockColorDispatcher.getInstance().getDispatch(block);
                    int c = colours.getWorldColor(world, pos, quad.tint);
                    rgb = c >>> 16 & 255 | c & 0xff00 | (c & 255) << 16;
                    lastTint = quad.tint;
                }
                tint = rgb;
            }
            light(quad, p, block.emission, ambient && quad.shaded);
            write(dst, quad, pos, x, y, z, tint);
            drawn++;
        }
        if (drawn == 0) return 0;
        out.data.vertexCount += drawn * 6;
        return 1;
    }

    /** BlockModelGeneric.cullSide and the two subclasses that only add to it. */
    private boolean covered(BlockModelGeneric<?> source, WorldSource world, TilePosc pos, int q, Direction dir) {
        if (rule == ASK || rule == BOUNDED && (dir == Direction.UP || dir == Direction.DOWN))
            return source.cullSide(world, pos, dir);
        return self && rawIds[q] == selfId || opaque(q);
    }

    /** One of the cells this block looks at is a block whose light nobody has classified. */
    private boolean strange(int p) {
        for (int dy = -Y; dy <= Y; dy += Y)
            for (int dz = -Z; dz <= Z; dz += Z)
                for (int dx = -1; dx <= 1; dx++) {
                    int q = p + dy + dz + dx;
                    if (kind[q] == 2 && (cache.traits[rawIds[q]] & CubeModels.Cache.MYSTERY) != 0) return true;
                }
        return false;
    }

    private boolean opaque(int q) {
        int k = kind[q];
        return k != 0 && (k == 1 || (cache.traits[rawIds[q]] & CubeModels.Cache.OPAQUE) != 0);
    }

    private boolean solid(int q) {
        int k = kind[q];
        return k != 0 && (k == 1 || (cache.traits[rawIds[q]] & CubeModels.Cache.SOLID) != 0);
    }

    private float brightness(int q, float least) {
        int k = kind[q];
        if (k == 0) return 1.0f;
        float dark = 1.0f;
        if (k == 2) {
            int t = cache.traits[rawIds[q]];
            dark = (t & CubeModels.Cache.LEAFY) != 0 ? leafShade : (t & CubeModels.Cache.DARK) != 0 ? 1.0f : 0.0f;
        }
        return Math.max(1.0f - dark, least);
    }

    private byte light(int q, byte emission, int glow) {
        byte l = LightIndexHelper.max(lights[q], emission);
        if (kind[q] == 2 && (cache.traits[rawIds[q]] & CubeModels.Cache.INTERIOR) != 0) {
            // Up to eight quads around it ask for each of their corners.
            int known = interiors[q];
            if (known == 0) {
                interiors[q] = (short) (known = 256 | interior(q) & 255);
                lit = true;
            }
            l = LightIndexHelper.max(l, (byte) known);
        }
        return (l & 15) < glow ? (byte) (l & 0xf0 | glow & 15) : l;
    }

    /** Slabs and stairs show the brightest light around them. */
    private byte interior(int q) {
        int y = q / Y, z = q % Y / Z, x = q % Z, height = baseY + y - 1;
        if (x == 0 || x == 17 || y == 0 || y == 17 || z == 0 || z == 17 || height == 0 || height == 255)
            return activeWorld.getLightIndex(inside.set(baseX + x - 1, height, baseZ + z - 1), 0);
        byte[] l = lights;
        return LightIndexHelper.max(
                LightIndexHelper.max(l[q], LightIndexHelper.max(l[q + 1], l[q - 1])),
                LightIndexHelper.max(
                        LightIndexHelper.max(l[q + Y], l[q - Y]), LightIndexHelper.max(l[q + Z], l[q - Z])));
    }

    /** Fills shades and glows for the corners in vertex order. */
    private void light(RotatedModel.Quad quad, int p, int emission, boolean ambient) {
        int[] cells = quad.full ? quad.front : quad.level;
        byte emitted = (byte) emission;
        boolean flat = emission >= 15 || !ao;
        float tl, tr, bl, br;
        if (!ambient) {
            int c = p + cells[RotatedModel.CENTRE];
            Arrays.fill(glows, light(c, emitted, quad.glow));
            tl = tr = bl = br = flat ? 1.0f : brightness(c, quad.least);
        } else {
            smooth(cells, p, emitted, quad.glow);
            var mix = corners;
            shade(quad.front, p, quad.least, flat);
            tl = mix[0];
            tr = mix[1];
            br = mix[2];
            bl = mix[3];
            if (!quad.full) {
                shade(quad.level, p, quad.least, flat);
                float near = quad.depth, far = 1.0f - quad.depth;
                tl = mix[0] * near + tl * far;
                tr = mix[1] * near + tr * far;
                br = mix[2] * near + br * far;
                bl = mix[3] * near + bl * far;
            }
        }
        float a = quad.top * tl + (1.0f - quad.top) * bl, b = quad.top * tr + (1.0f - quad.top) * br;
        float c = quad.bottom * tl + (1.0f - quad.bottom) * bl, d = quad.bottom * tr + (1.0f - quad.bottom) * br;
        shades[0] = (int) ((quad.left * a + (1.0f - quad.left) * b) * 255.0f) & 255;
        shades[1] = (int) ((quad.left * c + (1.0f - quad.left) * d) * 255.0f) & 255;
        shades[2] = (int) ((quad.right * c + (1.0f - quad.right) * d) * 255.0f) & 255;
        shades[3] = (int) ((quad.right * a + (1.0f - quad.right) * b) * 255.0f) & 255;
    }

    private void smooth(int[] cells, int p, byte emission, int glow) {
        boolean top = solid(p + cells[RotatedModel.TOP]), bottom = solid(p + cells[RotatedModel.BOTTOM]);
        boolean left = solid(p + cells[RotatedModel.LEFT]), right = solid(p + cells[RotatedModel.RIGHT]);
        byte centre = light(p + cells[RotatedModel.CENTRE], emission, glow);
        byte t = top ? centre : light(p + cells[RotatedModel.TOP], emission, glow);
        byte b = bottom ? centre : light(p + cells[RotatedModel.BOTTOM], emission, glow);
        byte l = left ? centre : light(p + cells[RotatedModel.LEFT], emission, glow);
        byte r = right ? centre : light(p + cells[RotatedModel.RIGHT], emission, glow);
        glows[0] = LightIndexHelper.avg(
                centre, l, t, corner(top && left, l, centre, p + cells[RotatedModel.TOP_LEFT], emission, glow));
        glows[1] = LightIndexHelper.avg(
                centre, l, b, corner(bottom && left, l, centre, p + cells[RotatedModel.BOTTOM_LEFT], emission, glow));
        glows[2] = LightIndexHelper.avg(
                centre, r, b, corner(bottom && right, r, centre, p + cells[RotatedModel.BOTTOM_RIGHT], emission, glow));
        glows[3] = LightIndexHelper.avg(
                centre, r, t, corner(top && right, r, centre, p + cells[RotatedModel.TOP_RIGHT], emission, glow));
    }

    private byte corner(boolean closed, byte side, byte centre, int q, byte emission, int glow) {
        return closed ? side : solid(q) ? centre : light(q, emission, glow);
    }

    /** Top left, top right, bottom right and bottom left. The order of additions is BTA's. */
    private void shade(int[] cells, int p, float least, boolean flat) {
        var mix = corners;
        if (flat) {
            Arrays.fill(mix, 1.0f);
            return;
        }
        boolean top = solid(p + cells[RotatedModel.TOP]), bottom = solid(p + cells[RotatedModel.BOTTOM]);
        boolean left = solid(p + cells[RotatedModel.LEFT]), right = solid(p + cells[RotatedModel.RIGHT]);
        float c = brightness(p + cells[RotatedModel.CENTRE], least);
        float l = brightness(p + cells[RotatedModel.LEFT], least),
                b = brightness(p + cells[RotatedModel.BOTTOM], least);
        float t = brightness(p + cells[RotatedModel.TOP], least), r = brightness(p + cells[RotatedModel.RIGHT], least);
        float bl = bottom && left ? l : brightness(p + cells[RotatedModel.BOTTOM_LEFT], least);
        float tl = top && left ? l : brightness(p + cells[RotatedModel.TOP_LEFT], least);
        float br = bottom && right ? r : brightness(p + cells[RotatedModel.BOTTOM_RIGHT], least);
        float tr = top && right ? r : brightness(p + cells[RotatedModel.TOP_RIGHT], least);
        mix[0] = (tl + l + t + c) / 4.0f;
        mix[1] = (t + c + tr + r) / 4.0f;
        mix[2] = (c + b + r + br) / 4.0f;
        mix[3] = (l + bl + c + b) / 4.0f;
    }

    private void write(ByteBuffer dst, RotatedModel.Quad quad, TilePosc pos, double x, double y, double z, long rgb) {
        int base = dst.position(), bx = pos.x(), by = pos.y(), bz = pos.z();
        double[] at = quad.at;
        long tint = rgb << 32 | (long) quad.normalX << 56;
        for (int c = 0; c < 4; c++) {
            // The section's own origin goes on last, as the tessellator would.
            float vx = (float) (shiftX + (at[c * 3] + bx + x)), vy = (float) (at[c * 3 + 1] + by + y);
            float vz = (float) (shiftZ + (at[c * 3 + 2] + bz + z));
            int u = quad.uv[c * 2], v = quad.uv[c * 2 + 1];
            long xy = Float.floatToRawIntBits(vx) & 0xffffffffL | (long) Float.floatToRawIntBits(vy) << 32;
            long zn = Float.floatToRawIntBits(vz) & 0xffffffffL | tint;
            long uv = quad.normalYZ | (u & 0xffffffffL) << 16 | (long) v << 48;
            int tail = v >>> 16 | shades[c] << 16 | (glows[c] & 255) << 24;
            putVertex(dst, base + (c == 3 ? 140 : c * 28), xy, zn, uv, tail);
            if (c == 0) putVertex(dst, base + 84, xy, zn, uv, tail);
            else if (c == 2) putVertex(dst, base + 112, xy, zn, uv, tail);
        }
        dst.position(base + 168);
    }

    /** Fast padded-section lookup for LightingCache.getLightIndex (Integer.MIN_VALUE = fallback). */
    public int lightIndex(WorldSource world, TilePosc pos, int emission) {
        if (!active || world != activeWorld) return Integer.MIN_VALUE;
        int rx = pos.x() - baseX + 1;
        int ry = pos.y() - baseY + 1;
        int rz = pos.z() - baseZ + 1;
        if (rx < 0 || rx >= 18 || ry < 0 || ry >= 18 || rz < 0 || rz >= 18) return Integer.MIN_VALUE;
        int idx = ry * Y + rz * Z + rx;
        if (kind[idx] == 2) return Integer.MIN_VALUE;
        return LightIndexHelper.max(lights[idx], (byte) emission);
    }

    /** Fast padded-section lookup for LightingCache.getOpacity (-1 = fallback, 0 = false, 1 = true). */
    public int solidAt(WorldSource world, TilePosc pos) {
        if (!active || world != activeWorld) return -1;
        int rx = pos.x() - baseX + 1;
        int ry = pos.y() - baseY + 1;
        int rz = pos.z() - baseZ + 1;
        if (rx < 0 || rx >= 18 || ry < 0 || ry >= 18 || rz < 0 || rz >= 18) return -1;
        int k = kind[ry * Y + rz * Z + rx];
        return k == 2 ? -1 : k;
    }

    /** One of BTA's render passes over the section, in BTA's block order. */
    void render(int pass, TessellatorTerrainImpl out) {
        byte[] k = kind;
        CubeModels.Cache c = cache;
        byte[] kt = c.kind, ct = c.cullable, lt = c.layer, ft = c.flags;
        TilePos pos = cursor;
        for (int ly = 0; ly < 16; ly++)
            for (int lz = 0; lz < 16; lz++) {
                int row = (ly + 1) * Y + (lz + 1) * Z + 1;
                for (int lx = 0; lx < 16; lx++) {
                    int p = row + lx, id = rawIds[p];
                    if (id == 0 || lt[id] != pass + 1 || (ft[id] & CubeModels.Cache.HOLLOW) != 0) continue;
                    if (!unknown
                            && (k[p - 1] & k[p + 1] & k[p - Z] & k[p + Z] & k[p - Y] & k[p + Y]) == 1
                            && ct[id] == 1
                            && !(RendererChoice.AUDIT && lx > 0 && lx < 15 && ly > 0 && ly < 15 && lz > 0 && lz < 15))
                        continue;
                    boolean sunk = !unknown && c.fluid[id] > 0 && sunk(c.fluid, p, id);
                    if (sunk && !RendererChoice.AUDIT) continue;
                    int before = out.data.vertexCount;
                    if (!unknown
                            && kt[id] == CubeModels.Cache.CUBE
                            && tryEmitCube(c.shapes[id], p, lx, ly, lz, out) >= 0) continue;
                    // ChunkRendererMultiDraw.renderBlock
                    out.setLightmapCoord2i(15, 15);
                    out.setColor4i(255, 255, 255, 255);
                    out.setTextureUV(0.0, 0.0);
                    out.setShade1i(255);
                    c.models[id].render(out, activeWorld, pos.set(baseX + lx, baseY + ly, baseZ + lz));
                    if (sunk && out.data.vertexCount != before)
                        throw new AssertionError("a fluid block with no open side was drawn");
                }
            }
    }

    /** Whether a fluid has more of itself above, and that or a full block on every other side. */
    private boolean sunk(byte[] fluid, int p, int id) {
        byte own = fluid[id];
        return fluid[rawIds[p + Y]] == own
                && closed(own, fluid[rawIds[p - Y]])
                && closed(own, fluid[rawIds[p - 1]])
                && closed(own, fluid[rawIds[p + 1]])
                && closed(own, fluid[rawIds[p - Z]])
                && closed(own, fluid[rawIds[p + Z]]);
    }

    private static boolean closed(byte own, byte other) {
        return other == own || other == CubeModels.Cache.WALL;
    }

    private int tryEmitCube(Shape shape, int p, int lx, int ly, int lz, TessellatorTerrainImpl out) {
        byte[] k = kind;
        var faces = shape.faces();
        int mask = 0;
        boolean useAo = ao && shape.ambient();
        for (int fi = 0; fi < 6; fi++) {
            Face face = faces.get(fi);
            int q = p + face.step();
            int nk = k[q];
            if (nk == 1) continue;
            if (nk != 0) return -1;
            if (useAo) {
                int up = face.up(), left = face.left();
                if (((k[q + up]
                                        | k[q - up]
                                        | k[q + left]
                                        | k[q - left]
                                        | k[q + up + left]
                                        | k[q + up - left]
                                        | k[q - up + left]
                                        | k[q - up - left])
                                & 2)
                        != 0) return -1;
            }
            mask |= 1 << fi;
        }
        if (mask == 0) return 0;
        int faceCount = Integer.bitCount(mask);
        out.data.resizeIfNeeded(faceCount * 168);
        ByteBuffer dst = out.data.getBuffer();
        int rx = originX + lx, ry = originY + ly, rz = originZ + lz;
        for (int fi = 0; fi < 6; fi++) {
            if ((mask & (1 << fi)) == 0) continue;
            emitFace(dst, faces.get(fi), useAo, p, rx, ry, rz, 0xffffffL);
        }
        out.data.vertexCount += faceCount * 6;
        return 1;
    }

    private void emitFace(ByteBuffer dst, Face face, boolean useAo, int p, int rx, int ry, int rz, long rgb) {
        int q = p + face.step();
        byte[] k = kind;
        byte[] lv = lights;
        byte centerLight = lv[q];
        int base = dst.position();
        long tint = rgb << 32 | (long) face.nx() << 56;
        int normals = (face.ny() & 255) | (face.nz() & 255) << 8;
        var corners = face.corners();
        for (int c = 0; c < 4; c++) {
            int shade = 255;
            byte light = centerLight;
            if (useAo) {
                int side = c < 2 ? face.left() : -face.left();
                int vertical = (c == 0 || c == 3) ? face.up() : -face.up();
                boolean a = k[q + side] != 0, b = k[q + vertical] != 0;
                boolean diagonal = (a && b) || k[q + side + vertical] != 0;
                shade = (4 - (a ? 1 : 0) - (b ? 1 : 0) - (diagonal ? 1 : 0)) * 255 / 4;
                light = LightIndexHelper.avg(
                        light,
                        a ? light : lv[q + side],
                        b ? light : lv[q + vertical],
                        diagonal ? light : lv[q + side + vertical]);
            }
            Vertex vertex = corners.get(c);
            long xy = (Float.floatToRawIntBits(rx + vertex.x()) & 0xffffffffL)
                    | (long) Float.floatToRawIntBits(ry + vertex.y()) << 32;
            long zn = (Float.floatToRawIntBits(rz + vertex.z()) & 0xffffffffL) | tint;
            int rawV = Float.floatToRawIntBits(vertex.v());
            long uv = normals | (Float.floatToRawIntBits(vertex.u()) & 0xffffffffL) << 16 | (long) rawV << 48;
            int tail = (rawV >>> 16) | shade << 16 | (light & 255) << 24;
            int off = base + (c == 3 ? 140 : c * 28);
            putVertex(dst, off, xy, zn, uv, tail);
            if (c == 0) putVertex(dst, base + 84, xy, zn, uv, tail);
            else if (c == 2) putVertex(dst, base + 112, xy, zn, uv, tail);
        }
        dst.position(base + 168);
    }

    private static void putVertex(ByteBuffer dst, int offset, long xy, long zn, long uv, int tail) {
        dst.putLong(offset, xy);
        dst.putLong(offset + 8, zn);
        dst.putLong(offset + 16, uv);
        dst.putInt(offset + 24, tail);
    }
}
