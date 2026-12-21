package dev.kxnar.bta.mesh;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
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
    private static int haloHits;
    private static final boolean PACKED = AUDIT || Boolean.parseBoolean(System.getProperty("btaopt.packed","true"));
    private static boolean compact() { return PACKED; }
    private static final ThreadLocal<Scratch> OWNER = ThreadLocal.withInitial(Scratch::new);
    private static final short[] EMPTY = new short[4096];
    private static final byte[] DARK = new byte[4096];
    private static final AtomicLong GENERATION = new AtomicLong();

    public static void invalidate() { GENERATION.incrementAndGet(); }
    public static long epoch() { return GENERATION.get(); }

    static final class Scratch {
        final MeshLane lane = new MeshLane();
        final byte[] palette = new byte[16384];
        final byte[] cells = new byte[Section.SIZE], lights = new byte[Section.SIZE];
        final short[] raw = new short[Section.SIZE];
        final short[] centerRaw = new short[4096];
        final byte[] centerLights = new byte[4096];
        final int[] filled = new int[Section.Z * Section.Z];
        final Section.Shape[] shapes = new Section.Shape[256];
        final int[] ids = new int[256];
        final Chunk[] chunks = new Chunk[9];
        final TilePos cursor = new TilePos();
        ByteBuffer check;
        TessellatorTerrainImpl oracle;
        int count;
        boolean busy;
        long accepted, rejected, quads;
    }

    private final Scratch scratch;
    private final int x, y, z;
    private final long epoch, reuse;
    private final boolean ao;
    private final World world;
    private ChunkCache cache;
    int lease;
    private java.util.concurrent.FutureTask<Boolean> future;

    private Chunk chunk(int dx,int dz) {
        if (cache!=null) return cache.getChunk(scratch.cursor.set(x+16*dx,y,z+16*dz));
        return MeshBatch.owner().peek((MeshBatch.Residents)world.getChunkProvider(),(x>>4)+dx,(z>>4)+dz);
    }

    public static SectionJob speculate(World world,TilePos pos,long reuse) {
        if (!ENABLED || !PACKED || pos.y<=0 || pos.y>=240
                || !(world.getChunkProvider() instanceof MeshBatch.Residents)) return null;
        var batch=MeshBatch.owner();
        var scratch=batch.borrow();
        var job=new SectionJob(world,null,pos,reuse,scratch);
        try {
            Chunk c=job.chunk(0,0);
            if (c==null || c.getClass()!=Chunk.class) return null;
            ChunkSection part=c.getSection(pos.y>>4);
            if (part==null || part.getClass()!=ChunkSection.class || part.blocks==null
                    || part.blocks.length!=4096) return null;
            Section input=job.capture(part.blocks);
            if (input==null) return null;
            job.future=batch.submit(input,scratch.lane);
            return job.future==null ? null : job;
        } finally {
            if (job.future==null) batch.release(scratch);
        }
    }

    void discard() {
        // A running task that lost its revision keeps exclusive ownership of its scratch.
        if (future.isDone() && !future.isCancelled()) MeshBatch.owner().release(scratch);
        else future.cancel(false);
    }

    boolean resolve(ChunkCache actual,int capacity) {
        cache=actual;
        if (epoch!=GENERATION.get() || !read(true)) { discard(); return false; }
        // If the pool is saturated the owner can claim a queued task, exactly once.
        future.run();
        try {
            long start=MeshBatch.TIMED && !future.isDone() ? System.nanoTime():0;
            boolean done=future.get();
            if (start!=0) MeshBatch.owner().waitNs+=System.nanoTime()-start;
            if (done && scratch.lane.size()<=capacity) return true;
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        catch (java.util.concurrent.ExecutionException e) {
            if (AUDIT) throw new AssertionError(e.getCause());
        }
        discard();
        return false;
    }

    private void release() {
        if (future!=null) MeshBatch.owner().release(scratch);
        else scratch.busy=false;
    }

    private SectionJob(World world, ChunkCache cache, TilePos pos, long reuse, Scratch scratch) {
        this.world = world;
        this.cache = cache;
        this.reuse = reuse;
        this.scratch = scratch;
        this.epoch = GENERATION.get();
        this.ao = GameSettings.AMBIENT_OCCLUSION.value;
        x = pos.x; y = pos.y; z = pos.z;
    }

    private boolean read(boolean validate) {
        try { return readSlices(validate); }
        finally { Arrays.fill(scratch.chunks, null); }
    }

    private boolean readSlices(boolean validate) {
        var s = scratch;
        int cx = x >> 4, cy = y >> 4, cz = z >> 4;
        Chunk[] chunks = s.chunks;
        int idx = 0;
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            Chunk c = chunk(dx, dz);
            if (c == null || c.getClass() != Chunk.class || c.world != world
                    || c.pos.x != cx + dx || c.pos.z != cz + dz) return false;
            chunks[idx++] = c;
        }
        idx = 0;
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            Chunk c = chunks[idx++];
            int length = dx == 0 ? 16 : 1;
            int u = dx < 0 ? 0 : dx == 0 ? 1 : 17;
            for (int dy = -1; dy <= 1; dy++) {
                ChunkSection part = c.getSection(cy + dy);
                if (part == null || part.getClass() != ChunkSection.class) return false;
                var ids = part.blocks == null ? EMPTY : part.blocks;
                var light = part.lightData == null ? DARK : part.lightData;
                if (ids.length != 4096 || light.length != 4096) return false;
                if ((dx | dy | dz) == 0) {
                    if (validate) {
                        if (!Arrays.equals(ids, s.centerRaw) || !Arrays.equals(light, s.centerLights)) return false;
                    } else {
                        System.arraycopy(light, 0, s.centerLights, 0, 4096);
                    }
                    continue;
                }
                for (int v = 1 + Math.min(0, dy) + 16*Math.max(0, dy), ny = dy == 0 ? 17 : v+1; v < ny; v++) {
                    for (int w = 1 + Math.min(0, dz) + 16*Math.max(0, dz), nz = dz == 0 ? 17 : w+1; w < nz; w++) {
                        int src = ((v-1 & 15) << 8) | ((w-1 & 15) << 4) | (u-1 & 15);
                        int dest = v * Section.Y + w * Section.Z + u;
                        if (length == 1) {
                            if (validate) {
                                if (ids[src] != s.raw[dest] || light[src] != s.lights[dest]) return false;
                            } else {
                                s.raw[dest] = ids[src];
                                s.lights[dest] = light[src];
                            }
                        } else if (validate) {
                            if (!Arrays.equals(ids, src, src+16, s.raw, dest, dest+16)
                                    || !Arrays.equals(light, src, src+16, s.lights, dest, dest+16)) return false;
                        } else {
                            System.arraycopy(ids, src, s.raw, dest, 16);
                            System.arraycopy(light, src, s.lights, dest, 16);
                        }
                    }
                }
            }
        }
        return true;
    }

    private boolean addCached(int id, Section.Shape shape) {
        var s = scratch;
        if (s.count >= 255) return false;
        s.ids[++s.count] = id;
        s.shapes[s.count] = shape;
        s.palette[id] = (byte)s.count;
        return true;
    }

    private Section capture(short[] center) {
        var s = scratch;
        Cubes.Cache c = Cubes.cache();
        if (!c.ready(epoch)) return null;
        for (int i = 1; i <= s.count; ++i) s.palette[s.ids[i]] = 0;
        s.count = 0;
        // Snapshot and validate every centre block before copying the 3x3x3 halo.
        System.arraycopy(center, 0, s.centerRaw, 0, 4096);
        short[] raw = s.centerRaw;
        for (int i = 0; i < 4096; i++) {
            int id = raw[i] & 0x3fff;
            if (id != 0 && s.palette[id] == 0) {
                if (c.classify(id) != Cubes.Cache.CUBE || !addCached(id, c.shapes[id])) return null;
            }
        }
        if (s.count == 0) return null;
        if (!read(false)) return null;
        // Translate only the 1-cell halo on the render thread; worker scatters centerRaw -> cells.
        for (int py = 0; py < 18; py++) {
            int yBase = py * Section.Y;
            boolean yBorder = py == 0 || py == 17;
            for (int pz = 0; pz < 18; pz++) {
                int zBase = yBase + pz * Section.Z;
                if (yBorder || pz == 0 || pz == 17) {
                    for (int px = 0; px < 18; px++) {
                        if (!mapHaloCell(s, c, zBase + px)) return null;
                    }
                } else {
                    if (!mapHaloCell(s, c, zBase) || !mapHaloCell(s, c, zBase + 17)) return null;
                }
            }
        }
        return new Section(x, y, z, ao, s.cells, s.lights, s.centerRaw, s.centerLights, s.palette,
                Arrays.copyOf(s.shapes, s.count + 1), s.filled);
    }

    private boolean mapHaloCell(Scratch s, Cubes.Cache c, int p) {
        int id = s.raw[p] & 0x3fff;
        if (id == 0) { s.cells[p] = 0; return true; }
        byte slot = s.palette[id];
        if (slot != 0) { s.cells[p] = slot; return true; }
        byte kind = c.classify(id);
        if (kind == Cubes.Cache.CUBE && addCached(id, c.shapes[id])) {
            s.cells[p] = s.palette[id];
            return true;
        }
        if (kind == Cubes.Cache.OPAQUE_BASE) {
            s.cells[p] = 1;
            if (AUDIT && ++haloHits == 1) System.out.println("AUDIT opaque halo active");
            return true;
        }
        return false;
    }

    public static SectionJob prepare(World w, ChunkCache cache, TilePos pos, long reuse, int capacity) {
        if (pos.y <= 0 || pos.y >= 240) return null;
        Scratch scratch = OWNER.get();
        if (scratch.busy) return null;
        scratch.busy = true;
        boolean success = false;
        try {
            var job = new SectionJob(w, cache, pos, reuse, scratch);
            short[] center = cache.getChunk(pos).getSection(pos.y >> 4).blocks;
            if (center == null || center.length != 4096) return null;
            Section input = job.capture(center);
            if (input == null || !scratch.lane.build(input,compact()) || scratch.lane.size() > capacity) return null;
            if (AUDIT) job.checkBytes();
            success = true;
            return job;
        } finally {
            if (!success) scratch.busy = false;
        }
    }

    public boolean valid(World current, TilePos pos, long currentReuse) {
        boolean ok = world == current && reuse == currentReuse && epoch == GENERATION.get()
                && pos.x == x && pos.y == y && pos.z == z && ao == GameSettings.AMBIENT_OCCLUSION.value
                && read(true);
        if (AUDIT && ok && future!=null) checkBytes();
        if (!ok) {
            scratch.rejected++;
            release();
        }
        return ok;
    }

    public boolean publish(TessellatorTerrainImpl output) {
        try {
            int bytes = scratch.lane.size();
            ByteBuffer target=output.data.getBuffer();
            if (!(Backend.ENABLED && ResidentTerrain.stage(scratch.lane,target))
                    && !(TerrainPackets.ENABLED && TerrainPackets.stage(scratch.lane,target))
                    && (!PackedUpload.ENABLED || !PackedUpload.stage(scratch.lane,target))) scratch.lane.write(target);
            output.data.vertexCount = bytes / 28;
            if (AUDIT) {
                ++scratch.accepted;
                scratch.quads += bytes / 168;
                if (scratch.accepted == 1 || scratch.accepted % 16 == 0)
                    System.out.println("AUDIT mesh sections=" + scratch.accepted + " quads=" + scratch.quads
                            + " stale=" + scratch.rejected + " transfer=" + scratch.lane.storage() + "/" + bytes);
            }
            return bytes != 0;
        } finally { release(); }
    }

    private void checkBytes() {
        var owner=OWNER.get();
        if (owner.oracle==null) {
            owner.oracle=new TessellatorTerrainImpl(65536);
            owner.check=ByteBuffer.allocate(2097152);
        }
        var t = owner.oracle;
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
        var actual = owner.check.clear();
        scratch.lane.write(actual);
        int difference = expected.mismatch(actual.flip());
        if (difference != -1 || rendered != actual.hasRemaining() || t.data.vertexCount*28 != actual.remaining())
            throw new AssertionError("worker mesh difference at " + x + "," + y + "," + z
                    + " byte=" + difference + " sizes=" + expected.remaining() + "/" + actual.remaining());
    }
}
