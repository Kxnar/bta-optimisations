package dev.kxnar.bta.lighting;

import dev.kxnar.bta.mesh.MeshScheduler;
import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.world.BlockCursor;
import dev.kxnar.bta.world.ChunkStreamer;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.util.helper.LightIndexHelper;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.lighting.LightingEngineLegacy;

/** Local lighting owner. Keep the same LIFO, merge window, recursion guards,
 * 64-box budget checkpoints, listener calls and asymmetric neighbor order. */
public final class LiveLightingEngine extends LightingEngineLegacy {
    private final LightUpdateStack.Queue lightingToUpdate = new LightUpdateStack.Queue();
    private int scheduling, processing;

    private Chunk loaded(int x, int z) {
        if (world.getChunkProvider() instanceof ChunkStreamer stream
                && stream.owns()
                && Integer.compareUnsigned(x + 32000000, 64000000) <= 0
                && Integer.compareUnsigned(z + 32000000, 64000000) <= 0) {
            Chunk hit = stream.lightColumn(x >> 4, z >> 4);
            if (AUDIT
                    && ((hit != null) != world.isBlockLoaded(x, 0, z)
                            || hit != null && world.getChunkFromBlockCoords(x, z) != hit))
                throw new AssertionError("light column identity");
            return hit;
        }
        return world.isBlockLoaded(x, 0, z) ? world.getChunkFromBlockCoords(x, z) : null;
    }

    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private static int reads, stencils, neighbors;
    private long boxes, cells, changed;

    public LiveLightingEngine(World world) {
        super(world);
    }

    public String stats() {
        return "LOCAL_LIGHT boxes=" + boxes + " cells=" + cells + " writes=" + changed + " peak="
                + lightingToUpdate.peak() + SharedLightPages.stats();
    }

    @Override
    public int pendingUpdates() {
        return lightingToUpdate.size();
    }

    @Override
    public void scheduleLightingUpdate(LightLayer layer, int x, int y, int z, int x1, int y1, int z1) {
        if (layer == LightLayer.Sky && world.getWorldType().hasCeiling()) return;
        scheduling++;
        try {
            if (scheduling == 50) return;
            int cx = (x + x1) / 2, cz = (z + z1) / 2;
            Chunk centre = loaded(cx, cz);
            if (centre == null || centre.isChunkEmpty()) return;
            int size = lightingToUpdate.size(), limit = Math.max(0, size - 12);
            for (int i = size - 1; i >= limit; i--) {
                var b = lightingToUpdate.get(i);
                if (b.layer == layer && b.expandToContain(x, y, z, x1, y1, z1)) return;
            }
            lightingToUpdate.push(layer, x, y, z, x1, y1, z1);
            if (lightingToUpdate.size() > 1_000_000) {
                System.getLogger("BTA Optimisations").log(System.Logger.Level.WARNING, "Lighting queue overflow");
                lightingToUpdate.subList(0, 500_000).clear();
            }
        } finally {
            --scheduling;
        }
    }

    private int lastVolume;

    @Override
    public boolean updatingLighting() {
        if (processing >= 50) return false;
        processing++;
        boolean own = !TickSlicer.away() && !MeshScheduler.spreading;
        if (own) MeshScheduler.spreading = true;
        try {
            long start = System.nanoTime();
            int n = 0;
            while (!lightingToUpdate.isEmpty()) {
                stepOne();
                if (((++n & 7) == 0 || lastVolume > 64) && System.nanoTime() - start > 1_500_000L) return true;
            }
            return false;
        } finally {
            --processing;
            if (own) MeshScheduler.spreading = false;
        }
    }

    /** Exposed for the per-step diagnostic, which also inspects the pending boxes. */
    public void stepOne() {
        LightUpdate b = lightingToUpdate.remove(lightingToUpdate.size() - 1);
        boxes++;
        int height = world.getHeightBlocks();
        int volume = lastVolume = (b.maxX - b.minX + 1) * (b.maxY - b.minY + 1) * (b.maxZ - b.minZ + 1);
        if (volume > 256 * height
                || height > 256
                || b.layer == null
                || !(world.getChunkProvider() instanceof ChunkStreamer)) {
            b.performLightUpdate(this, world);
        } else {
            int first = Math.max(0, b.minY), last = Math.min(height - 1, b.maxY);
            for (int x = b.minX; x <= b.maxX; x++)
                for (int z = b.minZ; z <= b.maxZ; z++) {
                    Chunk c = loaded(x, z);
                    if (c == null || c.isChunkEmpty()) continue;
                    boolean inside = (x & 15) > 0
                            && (x & 15) < 15
                            && (z & 15) > 0
                            && (z & 15) < 15
                            && c.getClass() == Chunk.class
                            && c.isAtLocation(x >> 4, z >> 4);
                    for (int y = first; y <= last; y++) {
                        boolean local = inside && y > 0 && y + 1 < height;
                        int update = relax(c, b.layer, x, y, z, local);
                        if (update < 0) continue;
                        changed++;
                        world.setLightValue(b.layer, x, y, z, update);
                        int value = Math.max(0, update - 1);
                        propagate(b.layer, x - 1, y, z, value);
                        propagate(b.layer, x, y - 1, z, value);
                        propagate(b.layer, x, y, z - 1, value);
                        if (x + 1 >= b.maxX) propagate(b.layer, x + 1, y, z, value);
                        if (y + 1 >= last) propagate(b.layer, x, y + 1, z, value);
                        if (z + 1 >= b.maxZ) propagate(b.layer, x, y, z + 1, value);
                        // A listener can change the provider cursor. Re-establish
                        // the positive match before reusing direct section reads.
                        if (inside && y < last) inside = loaded(x, z) == c;
                    }
                }
        }
        lightingToUpdate.recycle(b);
    }

    private int saved(Chunk c, LightLayer layer, int x, int y, int z) {
        byte[] bytes = c.getSection(y >> 4).lightData;
        int at = (y & 15) << 8 | (z & 15) << 4 | (x & 15);
        byte pair = bytes == null ? 0 : bytes[at];
        int value = layer == LightLayer.Sky
                ? LightIndexHelper.skyLightFromIndex(pair)
                : LightIndexHelper.blockLightFromIndex(pair);
        if (AUDIT) {
            if (world.getSavedLightValue(layer, x, y, z) != value)
                throw new AssertionError("packed light mismatch at " + x + "," + y + "," + z + " for " + c.pos);
            if (++reads == 10000) System.out.println("AUDIT exact light reads=10000");
        }
        return value;
    }

    private int edge(LightLayer layer, int x, int y, int z) {
        if (y < 0 || y >= world.getHeightBlocks() || x < -32000000 || x > 32000000 || z < -32000000 || z > 32000000)
            return world.getSavedLightValue(layer, x, y, z);
        Chunk c = loaded(x, z);
        if (c == null) return 0;
        return c.getClass() == Chunk.class && y < 256
                ? saved(c, layer, x, y, z)
                : world.getSavedLightValue(layer, x, y, z);
    }

    private int relax(Chunk c, LightLayer layer, int x, int y, int z, boolean local) {
        cells++;
        int present = local ? saved(c, layer, x, y, z) : world.getSavedLightValue(layer, x, y, z);
        int id = local
                ? Blocks.getBlock(BlockCursor.blockLocal(c, x & 15, y, z & 15)).id()
                : world.getBlockId(x, y, z);
        int opacity = Math.max(1, Blocks.lightBlock[id]);
        boolean sky = layer == LightLayer.Sky;
        int emission = sky
                ? ((local ? y >= c.heightMap[(x & 15) | (z & 15) << 4] : world.canExistingBlockSeeTheSky(x, y, z))
                        ? 15
                        : 0)
                : Blocks.lightEmission[id];
        if (local
                && AUDIT
                && (id != world.getBlockId(x, y, z)
                        || sky && (emission == 15) != world.canExistingBlockSeeTheSky(x, y, z)))
            throw new AssertionError("light source mismatch " + x + "," + y + "," + z + " from " + c.pos + " block="
                    + id + " live=" + world.getBlockId(x, y, z) + " sky=" + sky + " source=" + emission + " visible="
                    + world.canExistingBlockSeeTheSky(x, y, z) + " current=" + world.getChunkFromBlockCoords(x, z).pos);
        int value = emission;
        // With a full emitter, six reads in the same local column group
        // cannot affect the output or the provider cursor.
        if (local && opacity < 15 && emission != 15) {
            int m = Math.max(saved(c, layer, x - 1, y, z), saved(c, layer, x + 1, y, z));
            m = Math.max(m, Math.max(saved(c, layer, x, y - 1, z), saved(c, layer, x, y + 1, z)));
            m = Math.max(m, Math.max(saved(c, layer, x, y, z - 1), saved(c, layer, x, y, z + 1)));
            value = Math.max(emission, m - opacity);
            if (AUDIT && ++stencils == 10000) System.out.println("AUDIT interior lighting=10000");
        } else if (!local && (opacity < 15 || emission != 0)) {
            int m = Math.max(edge(layer, x - 1, y, z), edge(layer, x + 1, y, z));
            m = Math.max(m, Math.max(edge(layer, x, y - 1, z), edge(layer, x, y + 1, z)));
            m = Math.max(m, Math.max(edge(layer, x, y, z - 1), edge(layer, x, y, z + 1)));
            value = Math.max(emission, m - opacity);
        }
        return present == value ? -1 : value;
    }

    /**
     * Two columns that were lit on their own now lie side by side. Light on one side that
     * the other knows nothing about goes on from there, as it would have if both had been
     * loaded. That includes lava that is dark until light gets next to it.
     *
     * @param x a corner of the new column, and the direction of the other one
     * @param top nothing above can differ
     */
    public void meet(int x, int z, int dx, int dz, int top) {
        for (int k = 0; k < 16; k++) {
            int ax = dx == 0 ? x + k : dx > 0 ? x + 15 : x,
                    az = dz == 0 ? z + k : dz > 0 ? z + 15 : z,
                    bx = ax + dx,
                    bz = az + dz;
            Chunk a = loaded(ax, az), b = loaded(bx, bz);
            if (a == null || b == null) return;
            for (int y = 0; y <= Math.min(top, 255); y++) {
                int here = saved(a, LightLayer.Block, ax, y, az), there = saved(b, LightLayer.Block, bx, y, bz);
                if (here == there) continue;
                boolean out = here > there;
                int id = Blocks.getBlock(
                                out
                                        ? BlockCursor.blockLocal(b, bx & 15, y, bz & 15)
                                        : BlockCursor.blockLocal(a, ax & 15, y, az & 15))
                        .id();
                int value =
                        Math.max(Blocks.lightEmission[id], Math.max(here, there) - Math.max(1, Blocks.lightBlock[id]));
                if (value <= Math.min(here, there)) continue;
                if (out) scheduleLightingUpdate(LightLayer.Block, bx, y, bz, bx, y, bz);
                else scheduleLightingUpdate(LightLayer.Block, ax, y, az, ax, y, az);
            }
        }
    }

    /** Block light that is out of date, but not lava that has been dark all along. */
    public void refresh(int x, int z, int x1, int z1) {
        for (int bx = x; bx <= x1; bx++)
            for (int bz = z; bz <= z1; bz++) {
                Chunk c = loaded(bx, bz);
                if (c == null || c.isChunkEmpty()) continue;
                for (int y = 0; y < world.getHeightBlocks(); y++) {
                    int value = relax(c, LightLayer.Block, bx, y, bz, false);
                    if (value < 0) continue;
                    if (world.getSavedLightValue(LightLayer.Block, bx, y, bz) == 0
                            && value == Blocks.lightEmission[world.getBlockId(bx, y, bz)]
                            && edge(LightLayer.Block, bx - 1, y, bz) == 0
                            && edge(LightLayer.Block, bx + 1, y, bz) == 0
                            && edge(LightLayer.Block, bx, y - 1, bz) == 0
                            && edge(LightLayer.Block, bx, y + 1, bz) == 0
                            && edge(LightLayer.Block, bx, y, bz - 1) == 0
                            && edge(LightLayer.Block, bx, y, bz + 1) == 0) continue;
                    scheduleLightingUpdate(LightLayer.Block, bx, y, bz, bx, y, bz);
                }
            }
    }

    private void propagate(LightLayer layer, int x, int y, int z, int expected) {
        if (layer == LightLayer.Sky && world.getWorldType().hasCeiling() || y < 0 || y >= world.getHeightBlocks())
            return;
        Chunk c = loaded(x, z);
        if (c == null) return;
        int value;
        if (c.getClass() == Chunk.class && y < 256) {
            if (layer == LightLayer.Sky) {
                if (y >= c.heightMap[(z & 15) << 4 | (x & 15)]) expected = 15;
            } else {
                int id = Blocks.getBlock(BlockCursor.blockLocal(c, x & 15, y, z & 15))
                        .id();
                expected = Math.max(expected, Blocks.lightEmission[id]);
            }
            value = saved(c, layer, x, y, z);
            if (AUDIT && ++neighbors == 1000) System.out.println("AUDIT exact neighbour requests=1000");
        } else {
            if (layer == LightLayer.Sky) {
                if (world.canExistingBlockSeeTheSky(x, y, z)) expected = 15;
            } else expected = Math.max(expected, Blocks.lightEmission[world.getBlockId(x, y, z)]);
            value = world.getSavedLightValue(layer, x, y, z);
        }
        if (value != expected) scheduleLightingUpdate(layer, x, y, z, x, y, z);
    }
}
