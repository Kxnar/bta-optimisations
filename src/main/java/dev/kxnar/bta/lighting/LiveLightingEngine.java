package dev.kxnar.bta.lighting;

import dev.kxnar.bta.mesh.MeshScheduler;
import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.world.BlockCells;
import dev.kxnar.bta.world.BlockCursor;
import dev.kxnar.bta.world.ChunkStreamer;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.util.helper.LightIndexHelper;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.lighting.LightingEngineLegacy;

/**
 * Updates light in the live world when a block changes. New columns are lit by
 * {@link ColumnLightSolver} before they get here.
 *
 * This is BTA's own algorithm with faster access to blocks and light. A change puts a box of blocks
 * on a stack. Taking a box off computes the light of every block in it, and each block whose light
 * changes puts its neighbours on the stack.
 *
 * Which blocks are looked at, and in which order, can be seen in the result: BTA stops after a while
 * and goes on in the next tick. So all of these must stay as they are in BTA: last in, first out; which
 * recent boxes a new one may be merged with; the limits on recursion; how often the clock is read; the
 * calls that tell listeners about a change; and that a block does not ask its far neighbours again
 * when they are next in the same box.
 */
public final class LiveLightingEngine extends LightingEngineLegacy {
    /** BTA's limits. */
    private static final int WORLD_EDGE = 32_000_000,
            DEEPEST_RECURSION = 50,
            MERGE_WINDOW = LightUpdateStack.MERGE_WINDOW,
            LARGEST_BOX = 256,
            MOST_PENDING = 1_000_000;

    private static final long TIME_PER_CALL_NANOS = 1_500_000;
    /** The clock is read after this many boxes, or after one with more blocks than that. */
    private static final int BOXES_PER_CLOCK_READ = 8, LARGE_BOX = 64;

    /** Only columns of this height have the layout that the direct reads expect. */
    private static final int COLUMN_HEIGHT = 256;

    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private static int auditedReads, auditedInside, auditedNeighbours;

    private final LightUpdateStack.Stack pending = new LightUpdateStack.Stack();
    /** How deep calls of {@link #scheduleLightingUpdate} and {@link #updatingLighting} are nested. */
    private int scheduling, processing;

    private int lastVolume;
    private long boxes, blocksVisited, blocksChanged;

    public LiveLightingEngine(World world) {
        super(world);
    }

    @Override
    public int pendingUpdates() {
        return pending.size();
    }

    @Override
    public void scheduleLightingUpdate(LightLayer layer, int x, int y, int z, int x1, int y1, int z1) {
        if (layer == LightLayer.Sky && world.getWorldType().hasCeiling()) return;
        scheduling++;
        try {
            if (scheduling == DEEPEST_RECURSION) return;
            Chunk centre = loadedChunk((x + x1) / 2, (z + z1) / 2);
            if (centre == null || centre.isChunkEmpty()) return;
            int size = pending.size(), oldest = Math.max(0, size - MERGE_WINDOW);
            for (int i = size - 1; i >= oldest; i--) {
                LightUpdate update = pending.get(i);
                if (update.layer == layer && update.expandToContain(x, y, z, x1, y1, z1)) return;
            }
            pending.push(layer, x, y, z, x1, y1, z1);
            if (pending.size() > MOST_PENDING) {
                System.getLogger("BTA Optimisations").log(System.Logger.Level.WARNING, "Lighting queue overflow");
                pending.subList(0, MOST_PENDING / 2).clear();
            }
        } finally {
            scheduling--;
        }
    }

    /** Works for a short while. Returns whether there is more to do. */
    @Override
    public boolean updatingLighting() {
        if (processing >= DEEPEST_RECURSION) return false;
        processing++;
        boolean tellMesher = !TickSlicer.onTickThread() && !MeshScheduler.spreadingLight;
        if (tellMesher) MeshScheduler.spreadingLight = true;
        try {
            long start = System.nanoTime();
            int done = 0;
            while (!pending.isEmpty()) {
                updateNextBox();
                done++;
                if ((done % BOXES_PER_CLOCK_READ == 0 || lastVolume > LARGE_BOX)
                        && System.nanoTime() - start > TIME_PER_CALL_NANOS) return true;
            }
            return false;
        } finally {
            processing--;
            if (tellMesher) MeshScheduler.spreadingLight = false;
        }
    }

    private void updateNextBox() {
        LightUpdate box = pending.remove(pending.size() - 1);
        boxes++;
        int height = world.getHeightBlocks();
        lastVolume = (box.maxX - box.minX + 1) * (box.maxY - box.minY + 1) * (box.maxZ - box.minZ + 1);
        if (lastVolume > LARGEST_BOX * height
                || height > COLUMN_HEIGHT
                || box.layer == null
                || !(world.getChunkProvider() instanceof ChunkStreamer)) box.performLightUpdate(this, world);
        else update(box, height);
        pending.recycle(box);
    }

    private void update(LightUpdate box, int height) {
        LightLayer layer = box.layer;
        int bottom = Math.max(0, box.minY), top = Math.min(height - 1, box.maxY);
        for (int x = box.minX; x <= box.maxX; x++)
            for (int z = box.minZ; z <= box.maxZ; z++) {
                Chunk chunk = loadedChunk(x, z);
                if (chunk == null || chunk.isChunkEmpty()) continue;
                // Whether all neighbours are in the same column, so that they can be read directly.
                boolean inside = (x & 15) > 0
                        && (x & 15) < 15
                        && (z & 15) > 0
                        && (z & 15) < 15
                        && chunk.getClass() == Chunk.class
                        && chunk.isAtLocation(x >> 4, z >> 4);
                for (int y = bottom; y <= top; y++) {
                    boolean direct = inside && y > 0 && y + 1 < height;
                    int old = direct ? readLight(chunk, layer, x, y, z) : world.getSavedLightValue(layer, x, y, z);
                    int level = direct ? levelInside(chunk, layer, x, y, z) : levelAnywhere(layer, x, y, z);
                    blocksVisited++;
                    if (level == old) continue;
                    blocksChanged++;
                    world.setLightValue(layer, x, y, z, level);
                    int spread = Math.max(0, level - 1);
                    updateNeighbour(layer, x - 1, y, z, spread);
                    updateNeighbour(layer, x, y - 1, z, spread);
                    updateNeighbour(layer, x, y, z - 1, spread);
                    if (x + 1 >= box.maxX) updateNeighbour(layer, x + 1, y, z, spread);
                    if (y + 1 >= top) updateNeighbour(layer, x, y + 1, z, spread);
                    if (z + 1 >= box.maxZ) updateNeighbour(layer, x, y, z + 1, spread);
                    // Whoever was told about the change may have loaded another column here.
                    if (inside && y < top) inside = loadedChunk(x, z) == chunk;
                }
            }
    }

    /** The light a block should have, for one whose neighbours are all in the same column. */
    private int levelInside(Chunk chunk, LightLayer layer, int x, int y, int z) {
        int id = Blocks.getBlock(BlockCursor.blockLocal(chunk, x & 15, y, z & 15))
                .id();
        int opacity = Math.max(1, Blocks.lightBlock[id]);
        boolean sky = layer == LightLayer.Sky;
        int source = !sky ? Blocks.lightEmission[id] : y >= chunk.heightMap[(z & 15) << 4 | x & 15] ? 15 : 0;
        if (AUDIT) auditSource(chunk, id, sky, x, y, z, source);
        if (opacity >= 15 || source == 15) return source;
        int brightest = Math.max(readLight(chunk, layer, x - 1, y, z), readLight(chunk, layer, x + 1, y, z));
        brightest = Math.max(brightest, readLight(chunk, layer, x, y - 1, z));
        brightest = Math.max(brightest, readLight(chunk, layer, x, y + 1, z));
        brightest = Math.max(brightest, readLight(chunk, layer, x, y, z - 1));
        brightest = Math.max(brightest, readLight(chunk, layer, x, y, z + 1));
        if (AUDIT && ++auditedInside == 10000) System.out.println("AUDIT interior lighting=10000");
        return Math.max(source, brightest - opacity);
    }

    /** The same for any block. */
    private int levelAnywhere(LightLayer layer, int x, int y, int z) {
        int id = world.getBlockId(x, y, z);
        int opacity = Math.max(1, Blocks.lightBlock[id]);
        int source =
                layer != LightLayer.Sky ? Blocks.lightEmission[id] : world.canExistingBlockSeeTheSky(x, y, z) ? 15 : 0;
        if (opacity >= 15 && source == 0) return source;
        int brightest = Math.max(lightAt(layer, x - 1, y, z), lightAt(layer, x + 1, y, z));
        brightest = Math.max(brightest, lightAt(layer, x, y - 1, z));
        brightest = Math.max(brightest, lightAt(layer, x, y + 1, z));
        brightest = Math.max(brightest, lightAt(layer, x, y, z - 1));
        brightest = Math.max(brightest, lightAt(layer, x, y, z + 1));
        return Math.max(source, brightest - opacity);
    }

    /** Puts a block on the stack unless it has the light that spreads to it from its neighbour. */
    private void updateNeighbour(LightLayer layer, int x, int y, int z, int expected) {
        boolean sky = layer == LightLayer.Sky;
        if (sky && world.getWorldType().hasCeiling() || y < 0 || y >= world.getHeightBlocks()) return;
        Chunk chunk = loadedChunk(x, z);
        if (chunk == null) return;
        int level;
        if (chunk.getClass() == Chunk.class && y < COLUMN_HEIGHT) {
            if (sky) {
                if (y >= chunk.heightMap[(z & 15) << 4 | (x & 15)]) expected = 15;
            } else {
                int id = Blocks.getBlock(BlockCursor.blockLocal(chunk, x & 15, y, z & 15))
                        .id();
                expected = Math.max(expected, Blocks.lightEmission[id]);
            }
            level = readLight(chunk, layer, x, y, z);
            if (AUDIT && ++auditedNeighbours == 1000) System.out.println("AUDIT exact neighbour requests=1000");
        } else {
            if (sky) {
                if (world.canExistingBlockSeeTheSky(x, y, z)) expected = 15;
            } else expected = Math.max(expected, Blocks.lightEmission[world.getBlockId(x, y, z)]);
            level = world.getSavedLightValue(layer, x, y, z);
        }
        if (level != expected) scheduleLightingUpdate(layer, x, y, z, x, y, z);
    }

    // ---- For columns that a worker has lit.

    /**
     * Two columns that were lit on their own now lie side by side. Light on one side that
     * the other knows nothing about goes on from there, as it would have if both had been
     * loaded. That includes lava that is dark until light gets next to it.
     *
     * @param x the lowest corner of the new column
     * @param dx the direction of the other one
     * @param top nothing above can differ
     */
    public void joinColumns(int x, int z, int dx, int dz, int top) {
        for (int i = 0; i < 16; i++) {
            int x1 = dx == 0 ? x + i : dx > 0 ? x + 15 : x, z1 = dz == 0 ? z + i : dz > 0 ? z + 15 : z;
            int x2 = x1 + dx, z2 = z1 + dz;
            Chunk chunk1 = loadedChunk(x1, z1), chunk2 = loadedChunk(x2, z2);
            if (chunk1 == null || chunk2 == null) return;
            for (int y = 0; y <= Math.min(top, COLUMN_HEIGHT - 1); y++) {
                int light1 = readLight(chunk1, LightLayer.Block, x1, y, z1);
                int light2 = readLight(chunk2, LightLayer.Block, x2, y, z2);
                if (light1 > light2 && brightens(chunk2, x2, y, z2, light1, light2))
                    scheduleLightingUpdate(LightLayer.Block, x2, y, z2, x2, y, z2);
                else if (light2 > light1 && brightens(chunk1, x1, y, z1, light2, light1))
                    scheduleLightingUpdate(LightLayer.Block, x1, y, z1, x1, y, z1);
            }
        }
    }

    /** Whether light from a neighbour makes a block brighter than it is. */
    private static boolean brightens(Chunk chunk, int x, int y, int z, int neighbour, int light) {
        int id = Blocks.getBlock(BlockCursor.blockLocal(chunk, x & 15, y, z & 15))
                .id();
        return Math.max(Blocks.lightEmission[id], neighbour - Math.max(1, Blocks.lightBlock[id])) > light;
    }

    /** Updates block light that is out of date, but not lava that has been dark all along. */
    public void updateStaleBlockLight(int x, int z, int x1, int z1) {
        for (int bx = x; bx <= x1; bx++)
            for (int bz = z; bz <= z1; bz++) {
                Chunk chunk = loadedChunk(bx, bz);
                if (chunk == null || chunk.isChunkEmpty()) continue;
                for (int y = 0; y < world.getHeightBlocks(); y++) {
                    int old = world.getSavedLightValue(LightLayer.Block, bx, y, bz);
                    int level = levelAnywhere(LightLayer.Block, bx, y, bz);
                    blocksVisited++;
                    if (level == old || old == 0 && isDarkLava(bx, y, bz, level)) continue;
                    scheduleLightingUpdate(LightLayer.Block, bx, y, bz, bx, y, bz);
                }
            }
    }

    private boolean isDarkLava(int x, int y, int z, int level) {
        return level == Blocks.lightEmission[world.getBlockId(x, y, z)]
                && lightAt(LightLayer.Block, x - 1, y, z) == 0
                && lightAt(LightLayer.Block, x + 1, y, z) == 0
                && lightAt(LightLayer.Block, x, y - 1, z) == 0
                && lightAt(LightLayer.Block, x, y + 1, z) == 0
                && lightAt(LightLayer.Block, x, y, z - 1) == 0
                && lightAt(LightLayer.Block, x, y, z + 1) == 0;
    }

    // ---- Reading the world.

    private Chunk loadedChunk(int x, int z) {
        if (world.getChunkProvider() instanceof ChunkStreamer stream
                && stream.onGameThread()
                && Integer.compareUnsigned(x + WORLD_EDGE, 2 * WORLD_EDGE) <= 0
                && Integer.compareUnsigned(z + WORLD_EDGE, 2 * WORLD_EDGE) <= 0) {
            Chunk hit = stream.findOnGameThread(x >> 4, z >> 4);
            if (AUDIT
                    && ((hit != null) != world.isBlockLoaded(x, 0, z)
                            || hit != null && world.getChunkFromBlockCoords(x, z) != hit))
                throw new AssertionError("light column identity");
            return hit;
        }
        return world.isBlockLoaded(x, 0, z) ? world.getChunkFromBlockCoords(x, z) : null;
    }

    /** The light of a block in this column, which must be a plain {@link Chunk}. */
    private int readLight(Chunk chunk, LightLayer layer, int x, int y, int z) {
        byte[] light = chunk.getSection(y >> 4).lightData;
        byte both = light == null ? 0 : light[BlockCells.index(x, y, z)];
        int level = layer == LightLayer.Sky
                ? LightIndexHelper.skyLightFromIndex(both)
                : LightIndexHelper.blockLightFromIndex(both);
        if (AUDIT) {
            if (world.getSavedLightValue(layer, x, y, z) != level)
                throw new AssertionError("packed light mismatch at " + x + "," + y + "," + z + " for " + chunk.pos);
            if (++auditedReads == 10000) System.out.println("AUDIT exact light reads=10000");
        }
        return level;
    }

    private int lightAt(LightLayer layer, int x, int y, int z) {
        if (y < 0
                || y >= world.getHeightBlocks()
                || x < -WORLD_EDGE
                || x > WORLD_EDGE
                || z < -WORLD_EDGE
                || z > WORLD_EDGE) return world.getSavedLightValue(layer, x, y, z);
        Chunk chunk = loadedChunk(x, z);
        if (chunk == null) return 0;
        return chunk.getClass() == Chunk.class && y < COLUMN_HEIGHT
                ? readLight(chunk, layer, x, y, z)
                : world.getSavedLightValue(layer, x, y, z);
    }

    private void auditSource(Chunk chunk, int id, boolean sky, int x, int y, int z, int source) {
        if (id == world.getBlockId(x, y, z) && (!sky || (source == 15) == world.canExistingBlockSeeTheSky(x, y, z)))
            return;
        throw new AssertionError("light source mismatch " + x + "," + y + "," + z + " from " + chunk.pos + " block="
                + id + " live=" + world.getBlockId(x, y, z) + " sky=" + sky + " source=" + source + " visible="
                + world.canExistingBlockSeeTheSky(x, y, z) + " current=" + world.getChunkFromBlockCoords(x, z).pos);
    }

    public String stats() {
        return "LOCAL_LIGHT boxes=" + boxes + " cells=" + blocksVisited + " writes=" + blocksChanged + " peak="
                + pending.peak() + SharedLightPages.stats();
    }
}
