package dev.kxnar.bta.mesh;

import java.nio.*;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.block.color.BlockColor;
import net.minecraft.client.render.block.color.BlockColorDispatcher;
import net.minecraft.client.render.block.model.*;
import net.minecraft.client.render.block.model.generic.BlockModelGeneric;
import net.minecraft.client.render.block.model.generic.BlockModelGenericAxis;
import net.minecraft.client.render.block.model.generic.BlockModelGenericGrass;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import net.minecraft.core.block.Block;
import net.minecraft.core.util.helper.Direction;
import net.minecraft.core.util.helper.LightIndexHelper;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;
import org.useless.dragonfly.models.block.mojang.StaticBlockModelMojang;

import static dev.kxnar.bta.mesh.Section.*;

/**
 * Fast inline cube emitter, buried-block rejector, and padded 18x18x18 neighbour cache
 * for mixed sections on the render thread. Preserves exact block visitation order,
 * tessellator vertex bytes, and falls back to stock callbacks whenever a non-opaque
 * non-air neighbour touches an exposed face or its AO ring.
 */
public final class MixedEmitter {
    public interface Host {
        boolean btaopt$renderBlock(WorldSource source, BlockModel<?> model, TilePos pos);
    }

    public record FastFace(Face face, Direction dir, int tintIndex) {}
    public record FastModel(boolean ambient, boolean anyTint, FastFace[] faces) {}

    private static final boolean LITTLE = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
    private static final short[] EMPTY = new short[4096];
    private static final byte[] DARK = new byte[4096];
    private static final MixedEmitter INSTANCE = new MixedEmitter();
    private static MixedEmitter activeEmitter;
    private static Thread activeThread;

    // 0 = AIR or air-like (Block.class, non-solid, zero AO, non-emissive), 1 = Cubes.opaque (Block.class), 2 = OTHER
    private final byte[] kind = new byte[SIZE];
    private final byte[] lights = new byte[SIZE];
    private final short[] rawIds = new short[SIZE];
    private final Chunk[] chunks = new Chunk[9];
    private final TilePos cursor = new TilePos();
    private ChunkCache activeWorld;
    private short[] centerBlocks;
    private Cubes.Cache cache;
    private int baseX, baseY, baseZ, originX, originY, originZ;
    private boolean active, ao, wholePass0;

    public static MixedEmitter owner() { return INSTANCE; }

    public static MixedEmitter current() {
        MixedEmitter m = activeEmitter;
        return m != null && activeThread == Thread.currentThread() ? m : null;
    }

    public void end() {
        active = false;
        wholePass0 = false;
        activeWorld = null;
        centerBlocks = null;
        if (activeEmitter == this) {
            activeEmitter = null;
            activeThread = null;
        }
    }

    public boolean isWholePass0() { return wholePass0; }

    public boolean begin(ChunkCache world, TilePos min, ChunkSection center) {
        try { return capture(world, min, center); }
        finally { java.util.Arrays.fill(chunks, null); }
    }

    private boolean capture(ChunkCache world, TilePos min, ChunkSection center) {
        active = false;
        wholePass0 = false;
        activeWorld = null;
        if (!LITTLE || min.y <= 0 || min.y >= 240 || center.blocks == null || center.blocks.length != 4096)
            return false;
        Cubes.Cache c = Cubes.cache();
        if (!c.ready(SectionJob.epoch())) return false;
        int x = min.x, y = min.y, z = min.z;
        int cx = x >> 4, cy = y >> 4, cz = z >> 4;
        int ci = 0;
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            Chunk chunk = world.getChunk(cursor.set(x + 16 * dx, y, z + 16 * dz));
            if (chunk == null || chunk.getClass() != Chunk.class
                    || chunk.pos.x != cx + dx || chunk.pos.z != cz + dz) return false;
            chunks[ci++] = chunk;
        }
        byte[] kt = c.kind;
        byte[] lt = c.layer;
        boolean hasOpaque = false;
        boolean onlyPass0 = true;
        ci = 0;
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            Chunk chunk = chunks[ci++];
            int length = dx == 0 ? 16 : 1;
            int u = dx < 0 ? 0 : dx == 0 ? 1 : 17;
            for (int dy = -1; dy <= 1; dy++) {
                ChunkSection part = chunk.getSection(cy + dy);
                if (part == null || part.getClass() != ChunkSection.class) return false;
                short[] ids = part.blocks == null ? EMPTY : part.blocks;
                byte[] light = part.lightData == null ? DARK : part.lightData;
                if (ids.length != 4096 || light.length != 4096) return false;
                boolean isCenter = (dx | dy | dz) == 0;
                if (isCenter) {
                    for (int ly = 0; ly < 16; ly++) {
                        int ySrc = ly << 8;
                        int yDest = (ly + 1) * Y + 1;
                        for (int lz = 0; lz < 16; lz++) {
                            int src = ySrc | (lz << 4);
                            int dest = yDest + (lz + 1) * Z;
                            System.arraycopy(light, src, lights, dest, 16);
                            for (int k = 0; k < 16; k++) {
                                int id = ids[src + k] & 0x3fff;
                                rawIds[dest + k] = (short)id;
                                if (id == 0) {
                                    kind[dest + k] = 0;
                                    continue;
                                }
                                byte ck = kt[id];
                                if (ck == 0) ck = c.classify(id);
                                if (lt[id] != 1) onlyPass0 = false;
                                if (ck <= Cubes.Cache.OPAQUE_BASE) {
                                    kind[dest + k] = 1;
                                    hasOpaque = true;
                                } else {
                                    kind[dest + k] = ck == Cubes.Cache.AIR_LIKE ? (byte)0 : (byte)2;
                                }
                            }
                        }
                    }
                    continue;
                }
                for (int v = 1 + Math.min(0, dy) + 16 * Math.max(0, dy), ny = dy == 0 ? 17 : v + 1; v < ny; v++) {
                    for (int w = 1 + Math.min(0, dz) + 16 * Math.max(0, dz), nz = dz == 0 ? 17 : w + 1; w < nz; w++) {
                        int src = ((v - 1 & 15) << 8) | ((w - 1 & 15) << 4) | (u - 1 & 15);
                        int dest = v * Y + w * Z + u;
                        if (length == 1) {
                            lights[dest] = light[src];
                            int id = ids[src] & 0x3fff;
                            rawIds[dest] = (short)id;
                            if (id == 0) kind[dest] = 0;
                            else {
                                byte ck = kt[id];
                                if (ck == 0) ck = c.classify(id);
                                kind[dest] = ck <= Cubes.Cache.OPAQUE_BASE ? (byte)1
                                        : ck == Cubes.Cache.AIR_LIKE ? (byte)0 : (byte)2;
                            }
                        } else {
                            System.arraycopy(light, src, lights, dest, 16);
                            for (int k = 0; k < 16; k++) {
                                int id = ids[src + k] & 0x3fff;
                                rawIds[dest + k] = (short)id;
                                if (id == 0) kind[dest + k] = 0;
                                else {
                                    byte ck = kt[id];
                                    if (ck == 0) ck = c.classify(id);
                                    kind[dest + k] = ck <= Cubes.Cache.OPAQUE_BASE ? (byte)1
                                            : ck == Cubes.Cache.AIR_LIKE ? (byte)0 : (byte)2;
                                }
                            }
                        }
                    }
                }
            }
        }
        if (!hasOpaque && !onlyPass0) return false;
        this.activeWorld = world;
        this.centerBlocks = center.blocks;
        this.cache = c;
        this.baseX = x;
        this.baseY = y;
        this.baseZ = z;
        this.originX = x & 511;
        this.originY = y;
        this.originZ = z & 511;
        this.ao = GameSettings.AMBIENT_OCCLUSION.value;
        this.wholePass0 = onlyPass0;
        this.active = true;
        activeThread = Thread.currentThread();
        activeEmitter = this;
        return true;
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

    /** Fast inline emitter for unrotated unit-cube StaticBlockModelMojang models (e.g. grass, leaves, logs). */
    public int tryEmitFastModel(BlockModelGeneric<?> source, FastModel fm, WorldSource world,
                                TilePosc pos, TessellatorTerrainImpl out) {
        if (!active || world != activeWorld || source.block.emission != 0 || source.block.isLitInteriorSurface)
            return -1;
        int lx = pos.x() - baseX, ly = pos.y() - baseY, lz = pos.z() - baseZ;
        if (((lx | ly | lz) & ~15) != 0) return -1;
        int p = (ly + 1) * Y + (lz + 1) * Z + (lx + 1);
        byte[] k = kind;
        Class<?> cls = source.getClass();
        boolean standardCull = cls == BlockModelGeneric.class || cls == BlockModelGenericGrass.class
                || cls == BlockModelGenericAxis.class;
        boolean forceSelf = source.forceCullSelf;
        int selfId = source.block.getClass() == Block.class ? source.block.id() : -1;
        if (forceSelf && selfId < 0) standardCull = false;
        FastFace[] faces = fm.faces;
        int n = faces.length;
        int mask = 0, culledDirs = 0;
        boolean useAo = ao && fm.ambient;
        for (int fi = 0; fi < n; fi++) {
            FastFace ff = faces[fi];
            int dirBit = 1 << ff.dir.id;
            if ((culledDirs & dirBit) != 0) continue;
            Face f = ff.face;
            int q = p + f.step();
            int nk = k[q];
            if (standardCull) {
                if (nk == 1 || (forceSelf && rawIds[q] == selfId)) {
                    culledDirs |= dirBit;
                    continue;
                }
                if (nk != 0) return -1;
            } else {
                if (source.cullSide(world, pos, ff.dir)) {
                    culledDirs |= dirBit;
                    continue;
                }
                if (nk != 0) return -1;
            }
            if (useAo) {
                int up = f.up(), left = f.left();
                if (((k[q + up] | k[q - up] | k[q + left] | k[q - left]
                        | k[q + up + left] | k[q + up - left] | k[q - up + left] | k[q - up - left]) & 2) != 0)
                    return -1;
            }
            mask |= 1 << fi;
        }
        if (mask == 0) return 0;
        int faceCount = Integer.bitCount(mask);
        out.data.resizeIfNeeded(faceCount * 168);
        ByteBuffer dst = out.data.getBuffer();
        BlockColor color = null;
        boolean cacheTint = false;
        int cachedTintIdx = -1, cachedRgb = 0xffffff;
        if (fm.anyTint) {
            color = BlockColorDispatcher.getInstance().getDispatch(source.block);
            cacheTint = color != null && color.getClass().getName().startsWith("net.minecraft.client.render.block.color.");
        }
        int rx = originX + lx, ry = originY + ly, rz = originZ + lz;
        for (int fi = 0; fi < n; fi++) {
            if ((mask & (1 << fi)) == 0) continue;
            FastFace ff = faces[fi];
            long rgb = 0xffffffL;
            int ti = ff.tintIndex;
            if (ti >= 0 && color != null) {
                int argb;
                if (cacheTint && ti == cachedTintIdx) {
                    argb = cachedRgb;
                } else {
                    argb = color.getWorldColor(world, pos, ti);
                    if (cacheTint) { cachedTintIdx = ti; cachedRgb = argb; }
                }
                rgb = ((argb >>> 16) & 255L) | (argb & 0xff00L) | ((argb & 255L) << 16);
            }
            emitFace(dst, ff.face, useAo, p, rx, ry, rz, rgb);
        }
        out.data.vertexCount += faceCount * 6;
        return 1;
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
        return LightIndexHelper.max(lights[idx], (byte)emission);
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

    /** Whole pass-0 loop for mixed sections without tile entities or pass-1 blocks. */
    public boolean renderWholePass0(Host host, WorldSource source, TessellatorTerrainImpl out) {
        short[] blocks = centerBlocks;
        byte[] k = kind;
        Cubes.Cache c = cache;
        byte[] kt = c.kind;
        byte[] ct = c.cullable;
        Shape[] shapes = c.shapes;
        BlockModel<?>[] models = c.models;
        TilePos pos = cursor;
        int bx = baseX, by = baseY, bz = baseZ;
        boolean rendered = false;
        for (int ly = 0; ly < 16; ly++) {
            int yOff = ly << 8;
            int yp = (ly + 1) * Y;
            for (int lz = 0; lz < 16; lz++) {
                int zOff = yOff | (lz << 4);
                int zp = yp + (lz + 1) * Z + 1;
                for (int lx = 0; lx < 16; lx++) {
                    int id = blocks[zOff | lx] & 0x3fff;
                    if (id == 0) continue;
                    int p = zp + lx;
                    if ((k[p - 1] & k[p + 1] & k[p - Z] & k[p + Z] & k[p - Y] & k[p + Y]) == 1) {
                        if (ct[id] == 1 && !(Backend.AUDIT && lx > 0 && lx < 15 && ly > 0 && ly < 15 && lz > 0 && lz < 15))
                            continue;
                    }
                    if (kt[id] == Cubes.Cache.CUBE) {
                        int r = tryEmitCube(shapes[id], p, lx, ly, lz, out);
                        if (r >= 0) {
                            if (r != 0) rendered = true;
                            continue;
                        }
                    }
                    BlockModel<?> model = models[id];
                    if (model.getClass() == BlockModelEmpty.class) continue;
                    if (host.btaopt$renderBlock(source, model, pos.set(bx + lx, by + ly, bz + lz))) rendered = true;
                }
            }
        }
        return rendered;
    }

    /**
     * Returns -1 to fall back to stock renderBlock, 0 if handled with no emitted
     * faces, or 1 if handled and at least one face was emitted into out.
     */
    public int tryRender(BlockModel<?> model, TilePos cell, TessellatorTerrainImpl out) {
        if (!active || model == null) return -1;
        if (model.getClass() == BlockModelEmpty.class) return 0;
        if (model.getClass() != BlockModelGeneric.class) return -1;
        int lx = cell.x - baseX, ly = cell.y - baseY, lz = cell.z - baseZ;
        if (((lx | ly | lz) & ~15) != 0) return -1;
        int p = (ly + 1) * Y + (lz + 1) * Z + (lx + 1);
        byte[] k = kind;
        boolean buried = (k[p - 1] & k[p + 1] & k[p - Z] & k[p + Z] & k[p - Y] & k[p + Y]) == 1;
        var generic = (BlockModelGeneric<?>)model;
        if (buried) {
            if (Backend.AUDIT && lx > 0 && lx < 15 && ly > 0 && ly < 15 && lz > 0 && lz < 15) return -1;
            if (generic.staticModel.getClass() == StaticBlockModelMojang.class
                    && generic.staticModel instanceof CompiledView view && view.btaopt$cullable()) {
                return 0;
            }
            return -1;
        }
        int id = centerBlocks[(ly << 8) | (lz << 4) | lx] & 0x3fff;
        Shape shape = cache.shape(id);
        if (shape == null || generic.block.id() != id || generic.forceCullSelf) return -1;
        return tryEmitCube(shape, p, lx, ly, lz, out);
    }

    private int tryEmitCube(Shape shape, int p, int lx, int ly, int lz, TessellatorTerrainImpl out) {
        byte[] k = kind;
        var faces = shape.faces();
        int mask = 0;
        boolean useAo = ao && shape.ambient();
        for (int fi = 0; fi < 6; fi++) {
            Face f = faces.get(fi);
            int q = p + f.step();
            int nk = k[q];
            if (nk == 1) continue;
            if (nk != 0) return -1;
            if (useAo) {
                int up = f.up(), left = f.left();
                if (((k[q + up] | k[q - up] | k[q + left] | k[q - left]
                        | k[q + up + left] | k[q + up - left] | k[q - up + left] | k[q - up - left]) & 2) != 0)
                    return -1;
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

    private void emitFace(ByteBuffer dst, Face f, boolean useAo, int p, int rx, int ry, int rz, long rgb) {
        int q = p + f.step();
        byte[] k = kind;
        byte[] lv = lights;
        byte centerLight = lv[q];
        int base = dst.position();
        long tint = rgb << 32 | (long)f.nx() << 56;
        int normals = (f.ny() & 255) | (f.nz() & 255) << 8;
        var corners = f.corners();
        for (int c = 0; c < 4; c++) {
            int shade = 255;
            byte light = centerLight;
            if (useAo) {
                int side = c < 2 ? f.left() : -f.left();
                int vertical = (c == 0 || c == 3) ? f.up() : -f.up();
                boolean a = k[q + side] != 0, b = k[q + vertical] != 0;
                boolean diagonal = (a && b) || k[q + side + vertical] != 0;
                shade = (4 - (a ? 1 : 0) - (b ? 1 : 0) - (diagonal ? 1 : 0)) * 255 / 4;
                light = LightIndexHelper.avg(light, a ? light : lv[q + side],
                        b ? light : lv[q + vertical], diagonal ? light : lv[q + side + vertical]);
            }
            Vertex v = corners.get(c);
            long xy = (Float.floatToRawIntBits(rx + v.x()) & 0xffffffffL) | (long)Float.floatToRawIntBits(ry + v.y()) << 32;
            long zn = (Float.floatToRawIntBits(rz + v.z()) & 0xffffffffL) | tint;
            int rawV = Float.floatToRawIntBits(v.v());
            long uv = normals | (Float.floatToRawIntBits(v.u()) & 0xffffffffL) << 16 | (long)rawV << 48;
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
