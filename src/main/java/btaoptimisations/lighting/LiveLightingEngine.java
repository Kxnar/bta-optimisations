package btaoptimisations.lighting;

import btaoptimisations.mesh.MeshScheduler;
import btaoptimisations.pacing.TickSlicer;
import btaoptimisations.startup.Audit;
import btaoptimisations.world.BlockCells;
import btaoptimisations.world.ChunkStreamer;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.util.helper.LightIndexHelper;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.lighting.LightingEngineLegacy;

/**
 * Updates the light when a block in the loaded world changes. New columns are lit by {@link ColumnLightSolver} before they
 * get here.
 *
 * <p>This is BTA's algorithm with faster access to blocks and light. A change puts a box of blocks on a stack. Taking a box
 * off the stack works out the light of each block in it, and a block whose light has changed puts its neighbours on the
 * stack.
 *
 * <p><b>Players can see the order</b>, because BTA stops after a while and continues in the next tick. So these must stay
 * as they are in BTA:
 *
 * <ul>
 *   <li>last in, first out
 *   <li>which recent boxes a new one can be merged with
 *   <li>the limits on recursion, and how often the clock is read
 *   <li>the calls that tell listeners about a change
 *   <li>that a block does not queue neighbours which are next in the same box anyway
 * </ul>
 */
public final class LiveLightingEngine extends LightingEngineLegacy {
    /** BTA's limits. */
    private static final int WORLD_EDGE = 32_000_000,
            DEEPEST_RECURSION = 50,
            MERGE_WINDOW = LightUpdateStack.MERGE_WINDOW,
            LARGEST_BOX = 256,
            MAX_PENDING = 1_000_000;

    private static final long NANOS_PER_CALL = 1_500_000;
    /** BTA reads the clock after each {@code BOXES_PER_CLOCK_READ} boxes, and after a box with more than {@code LARGE_BOX} blocks. */
    private static final int BOXES_PER_CLOCK_READ = 8, LARGE_BOX = 64;

    /** The direct reads only work for columns up to this height. */
    private static final int COLUMN_HEIGHT = 256;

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
            if (pending.size() > MAX_PENDING) {
                System.getLogger("BTA Optimisations").log(System.Logger.Level.WARNING, "Lighting queue overflow");
                pending.subList(0, MAX_PENDING / 2).clear();
            }
        } finally {
            scheduling--;
        }
    }

    /** Works for a short while. Returns whether there is anything left to do. */
    @Override
    public boolean updatingLighting() {
        if (processing >= DEEPEST_RECURSION) return false;
        processing++;
        boolean tellMesher = !TickSlicer.onTickThread() && !MeshScheduler.isSpreadingLight;
        if (tellMesher) MeshScheduler.isSpreadingLight = true;
        try {
            long start = System.nanoTime();
            int done = 0;
            while (!pending.isEmpty()) {
                updateNextBox();
                done++;
                if ((done % BOXES_PER_CLOCK_READ == 0 || lastVolume > LARGE_BOX)
                        && System.nanoTime() - start > NANOS_PER_CALL) return true;
            }
            return false;
        } finally {
            processing--;
            if (tellMesher) MeshScheduler.isSpreadingLight = false;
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
                boolean neighboursAreInside = (x & 15) > 0
                        && (x & 15) < 15
                        && (z & 15) > 0
                        && (z & 15) < 15
                        && chunk.getClass() == Chunk.class
                        && chunk.isAtLocation(x >> 4, z >> 4);
                for (int y = bottom; y <= top; y++) {
                    boolean canReadDirectly = neighboursAreInside && y > 0 && y + 1 < height;
                    int old = canReadDirectly
                            ? readLight(chunk, layer, x, y, z)
                            : world.getSavedLightValue(layer, x, y, z);
                    int level = canReadDirectly ? levelInside(chunk, layer, x, y, z) : levelAnywhere(layer, x, y, z);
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
                    // Listeners hear about the change, and one of them may have replaced the column.
                    if (neighboursAreInside && y < top) neighboursAreInside = loadedChunk(x, z) == chunk;
                }
            }
    }

    /** The light that a block should have. All of its neighbours must be in the same column. */
    private int levelInside(Chunk chunk, LightLayer layer, int x, int y, int z) {
        int id = Blocks.getBlock(BlockCells.id(chunk, x & 15, y, z & 15)).id();
        int opacity = Math.max(1, Blocks.lightBlock[id]);
        boolean sky = layer == LightLayer.Sky;
        int source = !sky ? Blocks.lightEmission[id] : y >= chunk.heightMap[(z & 15) << 4 | x & 15] ? 15 : 0;
        if (Audit.ON) {
            Audit.check("blocks to light", id == world.getBlockId(x, y, z));
            if (sky) Audit.check("view of the sky", (source == 15) == world.canExistingBlockSeeTheSky(x, y, z));
        }
        if (opacity >= 15 || source == 15) return source;
        int brightest = Math.max(readLight(chunk, layer, x - 1, y, z), readLight(chunk, layer, x + 1, y, z));
        brightest = Math.max(brightest, readLight(chunk, layer, x, y - 1, z));
        brightest = Math.max(brightest, readLight(chunk, layer, x, y + 1, z));
        brightest = Math.max(brightest, readLight(chunk, layer, x, y, z - 1));
        brightest = Math.max(brightest, readLight(chunk, layer, x, y, z + 1));
        return Math.max(source, brightest - opacity);
    }

    /** The light that any block should have. */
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

    /** Puts a block on the stack if it does not have the light that a neighbour now passes on to it. */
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
                int id =
                        Blocks.getBlock(BlockCells.id(chunk, x & 15, y, z & 15)).id();
                expected = Math.max(expected, Blocks.lightEmission[id]);
            }
            level = readLight(chunk, layer, x, y, z);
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
     * Call this when two columns that were lit separately are now side by side. It queues updates along their border where
     * light from one has to continue into the other.
     *
     * @param x,z the lowest corner of the new column
     * @param dx,dz the direction of the other one
     * @param top the highest block that has to be checked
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

    private static boolean brightens(Chunk chunk, int x, int y, int z, int neighbourLight, int light) {
        int id = Blocks.getBlock(BlockCells.id(chunk, x & 15, y, z & 15)).id();
        return Math.max(Blocks.lightEmission[id], neighbourLight - Math.max(1, Blocks.lightBlock[id])) > light;
    }

    /** Queues updates for all blocks with outdated block light, except for {@link UnlitLava}. */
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
        if (world.getChunkProvider() instanceof ChunkStreamer streamer
                && streamer.onGameThread()
                // -WORLD_EDGE <= x <= WORLD_EDGE in one comparison: if x is too small, the sum is negative, which is
                // huge as an unsigned number.
                && Integer.compareUnsigned(x + WORLD_EDGE, 2 * WORLD_EDGE) <= 0
                && Integer.compareUnsigned(z + WORLD_EDGE, 2 * WORLD_EDGE) <= 0) {
            Chunk chunk = streamer.findOnGameThread(x >> 4, z >> 4);
            if (Audit.ON) {
                var expected = world.isBlockLoaded(x, 0, z) ? world.getChunkFromBlockCoords(x, z) : null;
                Audit.check("columns for light", chunk == expected);
            }
            return chunk;
        }
        return world.isBlockLoaded(x, 0, z) ? world.getChunkFromBlockCoords(x, z) : null;
    }

    /** @param chunk the column that the block is in. Must be exactly a {@link Chunk}. */
    private int readLight(Chunk chunk, LightLayer layer, int x, int y, int z) {
        byte[] light = chunk.getSection(y >> 4).lightData;
        byte both = light == null ? 0 : light[BlockCells.index(x, y, z)];
        int level = layer == LightLayer.Sky
                ? LightIndexHelper.skyLightFromIndex(both)
                : LightIndexHelper.blockLightFromIndex(both);
        if (Audit.ON) Audit.check("light of blocks", world.getSavedLightValue(layer, x, y, z) == level);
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

    public String stats() {
        return "LOCAL_LIGHT boxes=" + boxes + " cells=" + blocksVisited + " writes=" + blocksChanged + " peak="
                + pending.peak() + SharedLightPages.stats();
    }
}
