package dev.kxnar.bta.mesh;

import java.nio.ByteBuffer;
import java.util.Arrays;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.block.model.*;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import net.minecraft.core.block.*;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.pos.*;

/**
 * All live objects stay on the owner thread. Resolve the centre and halo after the actual
 * nine chunk requests. An exact second comparison rejects even unreported raw array edits.
 */
public final class SectionJob {
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    public static final boolean ENABLED = AUDIT || (Boolean.parseBoolean(System.getProperty("btaopt.mesh", "true"))
            && Runtime.getRuntime().availableProcessors() >= 4
            && !net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("halplibe"));
    private static final ThreadLocal<Scratch> OWNER = ThreadLocal.withInitial(Scratch::new);
    private static final short[] EMPTY = new short[4096];
    private static final byte[] DARK = new byte[4096];
    private static volatile long generation;

    public static void invalidate() { generation++; }

    private static final class Scratch {
        final MeshLane lane = new MeshLane();
        final byte[] palette = new byte[16384];
        final byte[] cells = new byte[Section.SIZE], lights = new byte[Section.SIZE];
        final short[] raw = new short[Section.SIZE];
        final Section.Shape[] shapes = new Section.Shape[256];
        final int[] ids = new int[256];
        final TilePos cursor = new TilePos();
        final ByteBuffer check = AUDIT ? ByteBuffer.allocate(2097152) : null;
        final TessellatorTerrainImpl oracle = AUDIT ? new TessellatorTerrainImpl(65536) : null;
        int count;
        boolean busy;
        long accepted, rejected, quads;
    }

    private final Scratch scratch;
    private final int x, y, z;
    private final long epoch, reuse;
    private final boolean ao;
    private final World world;
    private final ChunkCache cache;

    private SectionJob(World world, ChunkCache cache, TilePos pos, long reuse, Scratch scratch) {
        this.world = world;
        this.cache = cache;
        this.reuse = reuse;
        this.scratch = scratch;
        this.epoch = generation;
        this.ao = GameSettings.AMBIENT_OCCLUSION.value;
        x = pos.x; y = pos.y; z = pos.z;
    }

    private boolean read(boolean validate) {
        var s = scratch;
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            Chunk c = cache.getChunk(s.cursor.set(x + 16*dx, y, z + 16*dz));
            if (c.getClass() != Chunk.class || c.world != world
                    || c.pos.x != (x >> 4) + dx || c.pos.z != (z >> 4) + dz) return false;
            int length = dx == 0 ? 16 : 1;
            for (int dy = -1; dy <= 1; dy++) {
                ChunkSection part = c.getSection((y >> 4) + dy);
                if (part.getClass() != ChunkSection.class) return false;
                var ids = part.blocks == null ? EMPTY : part.blocks;
                var light = part.lightData == null ? DARK : part.lightData;
                if (ids.length != 4096 || light.length != 4096) return false;
                for (int v = 1 + Math.min(0, dy) + 16*Math.max(0, dy), ny = dy == 0 ? 17 : v+1; v < ny; v++) {
                    for (int w = 1 + Math.min(0, dz) + 16*Math.max(0, dz), nz = dz == 0 ? 17 : w+1; w < nz; w++) {
                        int u = dx < 0 ? 0 : dx == 0 ? 1 : 17;
                        int src = ((v-1 & 15) << 8) | ((w-1 & 15) << 4) | (u-1 & 15);
                        int dest = v * Section.Y + w * Section.Z + u;
                        if (validate) {
                            if (!Arrays.equals(ids, src, src+length, s.raw, dest, dest+length)
                                    || !Arrays.equals(light, src, src+length, s.lights, dest, dest+length)) return false;
                        } else {
                            System.arraycopy(ids, src, s.raw, dest, length);
                            System.arraycopy(light, src, s.lights, dest, length);
                        }
                    }
                }
            }
        }
        return true;
    }

    private Section capture() {
        var s = scratch;
        if (!Cubes.air() || !read(false)) return null;
        Arrays.fill(s.palette, (byte)0);
        s.count = 0;
        for (int p = 0; p < Section.SIZE; p++) {
            int id = s.raw[p] & 0x3fff;
            if (id != 0 && s.palette[id] == 0) {
                if (s.count >= 255) return null;
                var block = Blocks.getBlock(id);
                if (block.id() != id || !Cubes.opaque(block)) return null;
                var model = BlockModelDispatcher.getInstance().getDispatch(block);
                Section.Shape shape = Cubes.bake(block, model);
                if (shape == null) return null;
                s.ids[++s.count] = id;
                s.shapes[s.count] = shape;
                s.palette[id] = (byte)s.count;
            }
            s.cells[p] = s.palette[id];
        }
        return new Section(x, y, z, ao, s.cells, s.lights, Arrays.copyOf(s.shapes, s.count+1));
    }

    public static SectionJob prepare(World w, ChunkCache cache, TilePos pos, long reuse, int capacity) {
        if (pos.y <= 0 || pos.y >= 240) return null;
        Scratch scratch = OWNER.get();
        if (scratch.busy) return null;
        scratch.busy = true;
        boolean success = false;
        try {
            var job = new SectionJob(w, cache, pos, reuse, scratch);
            Section input = job.capture();
            if (input == null || !scratch.lane.build(input) || scratch.lane.size() > capacity) return null;
            if (AUDIT) job.checkBytes();
            success = true;
            return job;
        } finally {
            if (!success) scratch.busy = false;
        }
    }

    public boolean valid(World current, TilePos pos, long currentReuse) {
        boolean ok = world == current && reuse == currentReuse && epoch == generation
                && pos.x == x && pos.y == y && pos.z == z && ao == GameSettings.AMBIENT_OCCLUSION.value
                && read(true);
        if (!ok) {
            scratch.rejected++;
            scratch.busy = false;
        }
        return ok;
    }

    public boolean publish(TessellatorTerrainImpl output) {
        try {
            int bytes = scratch.lane.size();
            scratch.lane.write(output.data.getBuffer());
            output.data.vertexCount = bytes / 28;
            if (AUDIT) {
                ++scratch.accepted;
                scratch.quads += bytes / 168;
                if (scratch.accepted == 1 || scratch.accepted % 16 == 0)
                    System.out.println("AUDIT mesh sections=" + scratch.accepted + " quads=" + scratch.quads
                            + " stale=" + scratch.rejected);
            }
            return bytes != 0;
        } finally { scratch.busy = false; }
    }

    private void checkBytes() {
        var t = scratch.oracle;
        t.startDrawingQuads();
        t.setTranslation(-((x >> 9) << 9), 0, -((z >> 9) << 9));
        boolean rendered = false;
        TilePos cursor = scratch.cursor;
        for (int i = 0; i < 4096; i++) {
            cursor.set(x + (i & 15), y + (i >> 8), z + (i >> 4 & 15));
            BlockModel<?> model = BlockModelDispatcher.getInstance().getDispatch(cache.getBlockType(cursor));
            t.setLightmapCoord2i(15, 15);
            t.setColor4i(255, 255, 255, 255);
            t.setTextureUV(0.0, 0.0);
            t.setShade1i(255);
            rendered |= model.render(t, cache, cursor);
        }
        t.drawing = false;
        var expected = t.data.getBuffer().duplicate().flip();
        var actual = scratch.check.clear();
        scratch.lane.write(actual);
        int difference = expected.mismatch(actual.flip());
        if (difference != -1 || rendered != actual.hasRemaining() || t.data.vertexCount*28 != actual.remaining())
            throw new AssertionError("worker mesh difference at " + x + "," + y + "," + z
                    + " byte=" + difference + " sizes=" + expected.remaining() + "/" + actual.remaining());
    }
}
