package dev.kxnar.bta.worldgen;

import dev.kxnar.bta.world.ChunkMemoryPool;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.util.helper.MathHelper;
import net.minecraft.core.world.World;
import net.minecraft.core.world.biome.Biome;
import net.minecraft.core.world.generate.CavesLargeFeature;
import net.minecraft.core.world.generate.LargeFeature;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;

/**
 * CavesLargeFeature with each tunnel walked once.
 *
 * BTA walks every tunnel that starts within 8 chunks again for each of the 289
 * columns it might reach. The walk draws from its own seeded random and never
 * looks at the column, apart from when to give up on it. So the walk is kept as
 * a list of steps and each column only tests those steps and carves.
 */
public final class CaveCarver {
    public interface Source {
        int btaopt$minY();

        int btaopt$maxY();
    }

    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private static final int RADIUS = 8, SPAN = 128;
    private static final Walk[] NONE = new Walk[0];

    private record Range(int minY, int maxY) {}

    private record System(int x, int z, Walk[] walks) {}

    private final long seed, mulX, mulZ;
    private final int[] ocean;
    private final boolean[] wet;
    private final Map<Range, AtomicReferenceArray<System>> systems = new ConcurrentHashMap<>();
    /** Old-gen coordinate slabs owned by this world, returned to {@link ChunkMemoryPool} on close. */
    private final ArrayList<double[]> slabs = new ArrayList<>();

    private final ArrayList<Cursor> cursors = new ArrayList<>();
    /** BTA asks for the biome at column-local coordinates, so always near the world origin. */
    private final Biome[] origin = new Biome[256 * 256];

    private static final class Cursor {
        CaveCarver owner;
        double[] slab;
        int used;
    }

    private static final ThreadLocal<Cursor> SLAB_CURSOR = ThreadLocal.withInitial(Cursor::new);

    private double[] slab(int need) {
        Cursor cur = SLAB_CURSOR.get();
        if (cur.owner != this || cur.slab == null || cur.used + need > cur.slab.length) {
            double[] fresh = ChunkMemoryPool.caveSlab();
            synchronized (slabs) {
                slabs.add(fresh);
                if (cur.owner != this) {
                    cur.owner = this;
                    cursors.add(cur);
                }
            }
            cur.slab = fresh;
            cur.used = 0;
        }
        return cur.slab;
    }

    void release() {
        synchronized (slabs) {
            for (Cursor cur : cursors)
                if (cur.owner == this) {
                    cur.owner = null;
                    cur.slab = null;
                    cur.used = 0;
                }
            cursors.clear();
            ChunkMemoryPool.leaveCaves(slabs);
            slabs.clear();
        }
    }

    CaveCarver(World world) {
        seed = world.getRandomSeed();
        var rand = new Random(seed);
        mulX = rand.nextLong() / 2L * 2L + 1L;
        mulZ = rand.nextLong() / 2L * 2L + 1L;
        ocean = world.getWorldType().getOceanBlockIds();
        if (ocean.length == 0 || ocean[0] == 0) wet = null;
        else {
            wet = new boolean[0x4000];
            for (int id : ocean) wet[id] = true;
        }
    }

    private static final ThreadLocal<double[]> WALK_SCRATCH = ThreadLocal.withInitial(() -> new double[256 * 4]);
    private static final ThreadLocal<byte[]> LEFT_SCRATCH = ThreadLocal.withInitial(() -> new byte[256]);
    private static final double[] EMPTY_D = new double[0];
    private static final byte[] EMPTY_B = new byte[0];

    /** One tunnel. Only steps on which BTA could carve are kept. */
    private static final class Walk {
        final double maxRadius;
        final boolean room;
        /** Interleaved [x, y, z, width] per step inside a shared old-gen slab starting at {@link #base}. */
        final double[] coords;

        final int base;
        final byte[] left;
        final double flatten;
        final int steps;
        Walk first, second;
        // Column centres that any step of this tunnel or its branches can touch.
        double lowX = 1e30, highX = -1e30, lowZ = 1e30, highZ = -1e30;

        Walk(
                CaveCarver caves,
                long seed,
                double bx,
                double by,
                double bz,
                float radius,
                float yaw,
                float pitch,
                int at,
                int end,
                double flatten) {
            this.flatten = flatten;
            maxRadius = radius + 2.0f + 16.0f;
            float turn = 0, tilt = 0;
            var r = new SingleThreadRandom(seed);
            if (end <= 0) {
                int longest = RADIUS * 16 - 16;
                end = longest - r.nextInt(longest / 4);
            }
            boolean room = false;
            if (at == -1) {
                at = end / 2;
                room = true;
            }
            this.room = room;
            int branch = r.nextInt(end / 2) + end / 4;
            boolean steep = r.nextInt(6) == 0;
            double[] tmpD = WALK_SCRATCH.get();
            byte[] tmpL = LEFT_SCRATCH.get();
            int n = 0;
            Walk f = null, s = null;
            for (; at < end; at++) {
                double w = 1.5 + (double) (MathHelper.sin((float) at * (float) Math.PI / (float) end) * radius * 1.0f);
                float flat = MathHelper.cos(pitch), rise = MathHelper.sin(pitch);
                bx += (double) (MathHelper.cos(yaw) * flat);
                by += (double) rise;
                bz += (double) (MathHelper.sin(yaw) * flat);
                pitch = steep ? pitch * 0.92f : pitch * 0.7f;
                pitch += tilt * 0.1f;
                yaw += turn * 0.1f;
                tilt *= 0.9f;
                turn *= 0.75f;
                tilt += (r.nextFloat() - r.nextFloat()) * r.nextFloat() * 2.0f;
                turn += (r.nextFloat() - r.nextFloat()) * r.nextFloat() * 4.0f;
                if (!room && at == branch && radius > 1.0f) {
                    // Persist our steps before recursing, since children reuse the thread-local scratch.
                    long s1 = r.nextLong();
                    float r1 = r.nextFloat() * 0.5f + 0.5f;
                    long s2 = r.nextLong();
                    float r2 = r.nextFloat() * 0.5f + 0.5f;
                    this.steps = n;
                    if (n == 0) {
                        this.coords = EMPTY_D;
                        this.base = 0;
                        this.left = EMPTY_B;
                    } else {
                        int need = n * 4;
                        if (need <= 8192) {
                            double[] dest = caves.slab(need);
                            Cursor cur = SLAB_CURSOR.get();
                            this.coords = dest;
                            this.base = cur.used;
                            java.lang.System.arraycopy(tmpD, 0, dest, cur.used, need);
                            cur.used += need;
                        } else {
                            this.coords = Arrays.copyOf(tmpD, need);
                            this.base = 0;
                        }
                        this.left = Arrays.copyOf(tmpL, n);
                    }
                    f = new Walk(caves, s1, bx, by, bz, r1, yaw - 1.5707964f, pitch / 3.0f, at, end, 1.0);
                    s = new Walk(caves, s2, bx, by, bz, r2, yaw + 1.5707964f, pitch / 3.0f, at, end, 1.0);
                    this.first = f;
                    this.second = s;
                    include(f);
                    include(s);
                    return;
                }
                if (!room && r.nextInt(4) == 0) continue;
                if (n == tmpL.length) {
                    int cap = n * 2;
                    tmpD = Arrays.copyOf(tmpD, cap * 4);
                    tmpL = Arrays.copyOf(tmpL, cap);
                    WALK_SCRATCH.set(tmpD);
                    LEFT_SCRATCH.set(tmpL);
                }
                int base = n * 4;
                tmpD[base] = bx;
                tmpD[base + 1] = by;
                tmpD[base + 2] = bz;
                tmpD[base + 3] = w;
                tmpL[n++] = (byte) (end - at);
                double reach = 16.0 + w * 2.0;
                lowX = Math.min(lowX, bx - reach - 1);
                highX = Math.max(highX, bx + reach + 1);
                lowZ = Math.min(lowZ, bz - reach - 1);
                highZ = Math.max(highZ, bz + reach + 1);
            }
            this.steps = n;
            if (n == 0) {
                this.coords = EMPTY_D;
                this.base = 0;
                this.left = EMPTY_B;
            } else {
                int need = n * 4;
                if (need <= 8192) {
                    double[] dest = caves.slab(need);
                    Cursor cur = SLAB_CURSOR.get();
                    this.coords = dest;
                    this.base = cur.used;
                    java.lang.System.arraycopy(tmpD, 0, dest, cur.used, need);
                    cur.used += need;
                } else {
                    this.coords = Arrays.copyOf(tmpD, need);
                    this.base = 0;
                }
                this.left = Arrays.copyOf(tmpL, n);
            }
        }

        private void include(Walk w) {
            lowX = Math.min(lowX, w.lowX);
            highX = Math.max(highX, w.highX);
            lowZ = Math.min(lowZ, w.lowZ);
            highZ = Math.max(highZ, w.highZ);
        }
    }

    private Walk[] walk(int cx, int cz, Range range) {
        var random = new SingleThreadRandom((long) cx * mulX + (long) cz * mulZ ^ seed);
        int caves = random.nextInt(random.nextInt(random.nextInt(40) + 1) + 1);
        if (random.nextInt(15) != 0) caves = 0;
        if (caves == 0) return NONE;
        var walks = new ArrayList<Walk>();
        int height = range.maxY - range.minY;
        for (int i = 0; i < caves; i++) {
            double x = cx * 16 + random.nextInt(16);
            double y = range.minY + random.nextInt(random.nextInt(height - 8) + 8);
            double z = cz * 16 + random.nextInt(16);
            int branches = 1;
            if (random.nextInt(4) == 0) {
                walks.add(new Walk(
                        this, random.nextLong(), x, y, z, 1.0f + random.nextFloat() * 6.0f, 0.0f, 0.0f, -1, -1, 0.5));
                branches += random.nextInt(4);
            }
            for (int k = 0; k < branches; k++) {
                float yaw = random.nextFloat() * (float) Math.PI * 2.0f;
                float pitch = (random.nextFloat() - 0.5f) * 2.0f / 8.0f;
                float radius = random.nextFloat() * 2.0f + random.nextFloat();
                walks.add(new Walk(this, random.nextLong(), x, y, z, radius, yaw, pitch, 0, 0, 1.0));
            }
        }
        return walks.toArray(NONE);
    }

    /** The feature loop of ChunkGeneratorPerlin.doBlockGeneration. */
    static void generate(LargeFeature feature, WorkerWorld world, int bx, int bz, ChunkGeneratorResult result) {
        CaveCarver caves = world.pipeline.caves;
        if (feature.getClass() != CavesLargeFeature.class
                || !(feature instanceof Source source)
                || !(result instanceof BaseTerrain.Destination out)
                || feature.getRadiusChunk() != RADIUS
                || caves.ocean != world.getWorldType().getOceanBlockIds()
                        && !Arrays.equals(caves.ocean, world.getWorldType().getOceanBlockIds())) {
            feature.generate(world, bx, bz, result);
            return;
        }
        ChunkGeneratorResult check = null;
        if (AUDIT) {
            check = new ChunkGeneratorResult();
            var blocks = new short[16][];
            for (int i = 0; i < 16; i++) if (out.btaopt$blocks()[i] != null) blocks[i] = out.btaopt$blocks()[i].clone();
            ((BaseTerrain.Destination) check)
                    .btaopt$install(blocks, out.btaopt$counts().clone());
            feature.generate(world, bx, bz, check);
        }
        caves.new Cut(world, bx, bz, out, new Range(source.btaopt$minY(), source.btaopt$maxY())).run();
        if (check != null && !((BaseTerrain.Destination) check).btaopt$exact(out.btaopt$blocks(), out.btaopt$counts()))
            throw new AssertionError("caves diverged at " + bx + "," + bz);
    }

    private final class Cut {
        final WorkerWorld world;
        final int bx, bz;
        final short[][] blocks;
        final int[] counts;
        final Range range;
        final double midX, midZ;
        /** 0 unknown, 1 dry, 2 holds ocean blocks. */
        final byte[] seas = new byte[16];

        Cut(WorkerWorld world, int bx, int bz, BaseTerrain.Destination out, Range range) {
            this.world = world;
            this.bx = bx;
            this.bz = bz;
            this.range = range;
            blocks = out.btaopt$blocks();
            counts = out.btaopt$counts();
            midX = bx * 16 + 8;
            midZ = bz * 16 + 8;
        }

        void run() {
            var table = systems.computeIfAbsent(range, r -> new AtomicReferenceArray<>(SPAN * SPAN));
            for (int cx = bx - RADIUS; cx <= bx + RADIUS; cx++)
                for (int cz = bz - RADIUS; cz <= bz + RADIUS; cz++) {
                    int slot = (cx & SPAN - 1) * SPAN + (cz & SPAN - 1);
                    System system = table.get(slot);
                    if (system == null || system.x != cx || system.z != cz)
                        table.set(slot, system = new System(cx, cz, walk(cx, cz, range)));
                    for (Walk walk : system.walks) follow(walk);
                }
        }

        private void follow(Walk w) {
            if (midX < w.lowX || midX > w.highX || midZ < w.lowZ || midZ > w.highZ) return;
            double far = w.maxRadius * w.maxRadius;
            double[] c = w.coords;
            byte[] rem = w.left;
            for (int i = 0, b = w.base; i < w.steps; i++, b += 4) {
                double x = c[b], z = c[b + 2], dx = x - midX, dz = z - midZ, length = rem[i] & 255, width = c[b + 3];
                if (dx * dx + dz * dz - length * length > far) return;
                if (x < midX - 16.0 - width * 2.0
                        || z < midZ - 16.0 - width * 2.0
                        || x > midX + 16.0 + width * 2.0
                        || z > midZ + 16.0 + width * 2.0) continue;
                if (carve(x, c[b + 1], z, width, width * w.flatten) && w.room) return;
            }
            if (w.first != null) {
                follow(w.first);
                follow(w.second);
            }
        }

        private int block(int x, int y, int z) {
            if ((y & ~255) != 0) return 0;
            short[] ids = blocks[y >> 4];
            return ids == null ? 0 : ids[(y & 15) << 8 | z << 4 | x];
        }

        private void set(int x, int y, int z, int id) {
            if ((y & ~255) != 0) return;
            int section = y >> 4, cell = (y & 15) << 8 | z << 4 | x;
            short[] ids = blocks[section];
            if (ids == null) {
                if (id == 0) return;
                ids = blocks[section] = ChunkMemoryPool.blocks(true);
            }
            if (id == 0 && ids[cell] != 0) counts[section]--;
            else if (id != 0 && ids[cell] == 0) counts[section]++;
            ids[cell] = (short) id;
            // The lava in low caves is the ocean of some world types.
            if (wet != null && wet[id & 0x3fff]) seas[section] = 2;
        }

        private boolean sea(int y) {
            int section = y >> 4;
            if (seas[section] != 0) return seas[section] == 2;
            seas[section] = 1;
            if (blocks[section] != null)
                for (short id : blocks[section])
                    if (wet[id & 0x3fff]) {
                        seas[section] = 2;
                        break;
                    }
            return seas[section] == 2;
        }

        /** Whether the shell of the box touches the ocean. */
        private boolean flooded(int x0, int x1, int y0, int y1, int z0, int z1) {
            int low = Math.max(y0 - 1, Math.max(range.minY, 0)), high = Math.min(y1 + 1, Math.min(range.maxY, 256) - 1);
            boolean any = wet[0];
            for (int s = low >> 4; !any && s <= high >> 4; s++) any = sea(s << 4);
            if (!any) return false;
            for (int x = x0; x < x1; x++)
                for (int z = z0; z < z1; z++) {
                    boolean edge = x == x0 || x == x1 - 1 || z == z0 || z == z1 - 1;
                    for (int y = y1 + 1; y >= y0 - 1; y--) {
                        if (y >= range.minY && y < range.maxY && wet[block(x, y, z) & 0x3fff]) return true;
                        if (y != y0 - 1 && !edge) y = y0;
                    }
                }
            return false;
        }

        private boolean carve(double cx, double cy, double cz, double width, double height) {
            int x0 = Math.max(0, MathHelper.floor(cx - width) - bx * 16 - 1),
                    x1 = Math.min(16, MathHelper.floor(cx + width) - bx * 16 + 1);
            int y0 = Math.max(range.minY + 1, MathHelper.floor(cy - height) - 1),
                    y1 = Math.min(range.maxY - 8, MathHelper.floor(cy + height) + 1);
            int z0 = Math.max(0, MathHelper.floor(cz - width) - bz * 16 - 1),
                    z1 = Math.min(16, MathHelper.floor(cz + width) - bz * 16 + 1);
            if (wet != null && flooded(x0, x1, y0, y1, z0, z1)) return false;
            int lava = Blocks.FLUID_LAVA_STILL.id();
            for (int x = x0; x < x1; x++) {
                double u = ((double) (x + bx * 16) + 0.5 - cx) / width;
                for (int z = z0; z < z1; z++) {
                    double w = ((double) (z + bz * 16) + 0.5 - cz) / width;
                    if (u * u + w * w >= 1.0) continue;
                    boolean surface = false;
                    for (int y = y1 - 1; y >= y0; y--) {
                        double v = ((double) y + 0.5 - cy) / height;
                        if (!(v > -0.7) || !(u * u + v * v + w * w < 1.0)) continue;
                        // BTA cuts one block above the cell it tests.
                        int id = block(x, y + 1, z) & 0x3fff;
                        if (BlockTraits.SURFACE[id]) surface = true;
                        if (!BlockTraits.CARVED[id]) continue;
                        if (y < 10) set(x, y + 1, z, lava);
                        else {
                            set(x, y + 1, z, 0);
                            if (surface) cover(x, y, z);
                        }
                    }
                }
            }
            return true;
        }

        private void cover(int x, int y, int z) {
            var biome = y < 0 || y > 255 ? world.getBlockBiome(x, y, z) : origin[y << 8 | z << 4 | x];
            if (biome == null) origin[y << 8 | z << 4 | x] = biome = world.getBlockBiome(x, y, z);
            var soil = biome.getSurfaceProperties();
            if (block(x, y, z) == soil.getFillerBlock().id())
                set(x, y, z, soil.getTopBlock().id());
        }
    }
}
