package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static org.lwjgl.vulkan.VK13.*;

import dev.kxnar.bta.mesh.AtlasTransparency;
import dev.kxnar.bta.mesh.BufferSpaceAllocator;
import dev.kxnar.bta.mesh.MeshPacket;
import dev.kxnar.bta.mesh.QuadFacing;
import dev.kxnar.bta.mesh.RendererChoice;
import dev.kxnar.bta.mesh.VisibleSections;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.renderer.Shaders;
import net.minecraft.client.render.texture.stitcher.AtlasStitcher;
import net.minecraft.client.render.texture.stitcher.TextureRegistry;
import net.minecraft.core.world.World;
import org.joml.Math;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRPushDescriptor;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;
import org.lwjgl.vulkan.VkRenderingInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

/**
 * Every section the camera may see, in one buffer that the vertex shader reads.
 * The game thread writes finished packets straight into video memory where that
 * is mapped, which covers integrated GPUs and resizable BAR, and stages them
 * elsewhere. The space of a replaced packet is reused once no frame reads it.
 */
public final class TerrainRenderer implements MeshPacket.Store {
    private static final int START = 64 * M, MOST = 1 << 30;
    /** Quads that are cheaper to draw than another command. */
    private static final int GAP = 24;

    private VulkanDevice.Buffer buffer;
    private BufferSpaceAllocator space = new BufferSpaceAllocator(16);
    private long uploads, bytes, grown, commands, quads, frames, rebuilds;

    void open() {
        buffer = gpu.direct(START);
        VisibleSections.MAIN.store(this);
        initLists(listRoom);
    }

    private void initLists(int capacity) {
        int n = gpu.frames.length;
        lists = new VulkanDevice.Buffer[n];
        listInts = new IntBuffer[n];
        for (int i = 0; i < 2; i++) written[i] = new long[n];
        Arrays.fill(written[0], -1);
        Arrays.fill(written[1], -1);
        int size = listBytes(capacity);
        for (int i = 0; i < n; i++) {
            lists[i] = gpu.drawBuffer(size, "btaopt.localLists");
            listInts[i] =
                    lists[i].mapped.duplicate().order(ByteOrder.nativeOrder()).asIntBuffer();
        }
    }

    private static int listBytes(int r) {
        int fAt = r * 10 + BOXES * OcclusionProbe.WORDS;
        int wComp = fAt + ((BOXES + 31) >> 5) + 2 + r * 5 + 1;
        return (wComp + Math.min(r, 8192) * 5) * 4;
    }

    void close() {
        System.out.println(stats());
        VisibleSections.MAIN.store(null);
        if (buffer != null) buffer.free();
        for (var b : lists) if (b != null) b.free();
        if (coming != null) {
            var spare = coming.join();
            if (spare != null) spare.free();
            coming = null;
        }
        buffer = null;
    }

    @Override
    public int put(MeshPacket packet) {
        int size = packet.size + 15 & -16;
        long at = space.take(size);
        if (at + size > buffer.length && !pendingReclaim.isEmpty()) {
            space.free(at, size);
            reclaimAll();
            at = space.take(size);
        }
        if (at + size > buffer.length || early && coming != null && coming.isDone()) grow(at + size);
        else if (coming == null
                && buffer.length < MOST
                && pendingReclaim.isEmpty()
                && (space.top() > buffer.length - (buffer.length >>> 4) || space.used() > buffer.length / 8 * 7)) {
            prepare(next(buffer.length));
        }
        // While the GPU is still filling the lower part, anything written there from here would be lost.
        if (buffer.mapped != null && at >= filling) {
            if (packet.direct != null) buffer.mapped.put((int) at, packet.direct, 0, packet.size);
            else buffer.mapped.put((int) at, packet.data, 0, packet.size);
        } else {
            int from = gpu.reserve(size, 16);
            if (packet.direct != null) gpu.slot.arena.mapped.put(from, packet.direct, 0, packet.size);
            else gpu.slot.arena.mapped.put(from, packet.data, 0, packet.size);
            OpenGlOnVulkan.copy(gpu.slot.arena.id, buffer.id, from, at, size);
        }
        uploads++;
        bytes += size;
        return (int) (at >> 4);
    }

    @Override
    public void free(int at, int words) {
        gpu.slot.freed.add((long) words << 32 | at);
    }

    private final LongArrayList pendingReclaim = new LongArrayList();
    private long pendingBytes;

    /** No frame that could read these packets is still running. Amortize large teleports over frames. */
    void reclaim(Slot slot) {
        if (slot == filler) {
            filler = null;
            filling = 0;
        }
        int n = slot.freed.size();
        if (n > 0) {
            for (int i = 0; i < n; i++) {
                long range = slot.freed.getLong(i);
                pendingReclaim.add(range);
                pendingBytes += range >>> 32 << 4;
            }
            slot.freed.clear();
        }
        if (pendingReclaim.isEmpty()) return;
        if (pendingBytes == space.used()) {
            space.clear();
            pendingReclaim.clear();
            pendingBytes = 0;
            return;
        }
        int budget = Math.min(pendingReclaim.size(), 256);
        long deadline = System.nanoTime() + 250_000L;
        for (int i = 0; i < budget; i++) {
            long range = pendingReclaim.popLong();
            long bytes = range >>> 32 << 4;
            pendingBytes -= bytes;
            space.free((range & 0xffffffffL) << 4, bytes);
            if ((i & 31) == 31 && System.nanoTime() >= deadline) break;
        }
    }

    private void reclaimAll() {
        if (pendingBytes == space.used()) {
            space.clear();
            pendingReclaim.clear();
            pendingBytes = 0;
            return;
        }
        while (!pendingReclaim.isEmpty()) {
            long range = pendingReclaim.popLong();
            long bytes = range >>> 32 << 4;
            pendingBytes -= bytes;
            space.free((range & 0xffffffffL) << 4, bytes);
        }
    }

    /** The next buffer. Drivers clear new memory, which takes too long for a frame. */
    private CompletableFuture<VulkanDevice.Buffer> coming;
    /** The submission that copies the previous buffer, and how much of this one it writes. */
    private Slot filler;

    private long filling;

    private static int next(int length) {
        if (!gpu.discrete && length >= 128 * M) return (int) Math.min(MOST, length + 64L * M);
        return (int) Math.min(MOST, length * 2L);
    }

    /** Bytes to allow for each column. With 40,000 the buffer still had to grow in play at render distance 24. */
    private static final long COLUMN = Long.getLong("btaopt.columnBytes", 66_000);

    /** To be used as soon as it is there, and not only once the current one is full. */
    private boolean early;

    /**
     * Has room for a view of this many columns. Growing while the world loads
     * would copy all of it, and hold up the GPU while it clears the memory.
     */
    @Override
    public void expect(int columns) {
        OpenGlOnVulkan.pipe.prewarm();
        int size = buffer.length;
        while (size < MOST && size < columns * COLUMN) size = next(size);
        if (size == buffer.length || coming != null) return;
        early = true;
        prepare(size);
    }

    private void prepare(int size) {
        if (size > Integer.toUnsignedLong(gpu.storageLimit)) return;
        var result = coming = new CompletableFuture<>();
        var thread = new Thread(
                null,
                () -> {
                    VulkanDevice.Buffer made = null;
                    try {
                        made = gpu.direct(size);
                        // Otherwise the game thread takes the page faults.
                        if (made.mapped != null) for (int i = 0; i < size; i += 4096) made.mapped.put(i, (byte) 0);
                    } catch (Throwable full) {
                        // Growing reports it if there is still no memory by then.
                    } finally {
                        result.complete(made);
                    }
                },
                "BTA terrain memory",
                0,
                false);
        thread.setDaemon(true);
        thread.start();
    }

    private void grow(long need) {
        need(need <= Math.min(MOST, Integer.toUnsignedLong(gpu.storageLimit)), "terrain needs " + need + " bytes");
        var old = buffer;
        var made = coming == null ? null : coming.join();
        coming = null;
        early = false;
        if (made == null && old.length >= need) return;
        if (made != null && made.length < need) {
            made.free();
            made = null;
        }
        buffer = made != null ? made : gpu.direct((int) Math.min(MOST, Math.max(old.length * 2L, (need + M - 1) & -M)));
        int used = (int) Math.min(old.length, space.top());
        if (used > 0) {
            OpenGlOnVulkan.settle();
            OpenGlOnVulkan.copy(old.id, buffer.id, 0, 0, used);
            OpenGlOnVulkan.settle();
            filler = gpu.slot;
            filling = used;
        }
        // Earlier frames still read the old one.
        gpu.slot.retired.add(old::free);
        grown++;
    }

    // ---- Drawing.

    /** Bits of a draw's instance number: packet address, region, {@link MeshPacket#TABLE}. */
    static final int ADDRESS = (1 << 26) - 1, REGIONS = 32;

    /** The commands of one pass. */
    private static final class Pass {
        int[] list = new int[5 * 1024];
        int n, quads, sections;
        long version;

        void add(int first, int count, int instance, int copies) {
            quads += count;
            while (count > 0) {
                int part = Math.min(count, DrawPipelines.QUADS), i = n++ * 5;
                if (i == list.length) list = Arrays.copyOf(list, i * 2);
                list[i] = part * 6;
                list[i + 1] = copies;
                list[i + 2] = 0;
                list[i + 3] = first * 4;
                list[i + 4] = instance;
                first += part;
                count -= part;
            }
        }

        void clear() {
            n = quads = sections = 0;
            version++;
        }
    }

    private final Pass solid = new Pass(),
            cut = new Pass(),
            hidden = new Pass(),
            water = new Pass(),
            folded = new Pass();
    private long version = -1;
    private boolean single, nearest, layered, tested;
    // Regions of the current grid, 512 blocks wide.
    private int lowX, lowZ, wide;

    private int instance(VisibleSections view, int slot, int pass, MeshPacket packet) {
        int region = ((view.atZ[slot] >> 9) - lowZ) * wide + (view.atX[slot] >> 9) - lowX;
        return view.address[slot * 2 + pass] | region << 26 | packet.flags;
    }

    private static void runs(Pass pass, int[] starts, int from, int faces, int at) {
        int first = 0, end = 0;
        for (int run = 0; run < QuadFacing.COUNT; run++) {
            int a = starts[from + run], b = starts[from + run + 1];
            if (a == b || (faces & 1 << run) == 0) continue;
            if (a - end > GAP || end == 0) {
                pass.add(first, end - first, at, 1);
                first = a;
            }
            end = b;
        }
        pass.add(first, end - first, at, 1);
    }

    private static long box(int[] rows, int o) {
        return rows[o + VisibleSections.BOX] & 0xffffffffL | (long) rows[o + VisibleSections.BOX + 1] << 32;
    }

    private void shown(VisibleSections view, int[] rows, int o, int slot, int at, int faces) {
        int kind = rows[o + VisibleSections.BOX + 1] >>> VisibleSections.KIND & 3;
        if (kind == VisibleSections.WHOLE) {
            cut.add(0, rows[o + VisibleSections.QUADS], at, 1);
            return;
        }
        if (kind == VisibleSections.LONG) {
            int[] starts = view.parts[slot * 2].starts;
            runs(solid, starts, 0, faces, at);
            runs(cut, starts, QuadFacing.COUNT, faces, at);
            return;
        }
        int shown = faces | rows[o + VisibleSections.EMPTY] >>> 16;
        runs(solid, rows, o + VisibleSections.RUNS, 0, shown & QuadFacing.ALL, at);
        if (kind == VisibleSections.BOTH)
            runs(
                    cut,
                    rows,
                    o + VisibleSections.RUNS,
                    QuadFacing.COUNT,
                    (faces | rows[o + VisibleSections.EMPTY] >>> 16 + QuadFacing.COUNT) & QuadFacing.ALL,
                    at);
    }

    /** The same from {@link VisibleSections#rows}, for the runs from this one on. Those that are empty count as shown. */
    private static void runs(Pass pass, int[] rows, int o, int from, int shown, int at) {
        int first = 0, end = 0;
        while (shown != 0) {
            // Neighbouring runs that are shown make one range.
            int run = Integer.numberOfTrailingZeros(shown),
                    next = run + Integer.numberOfTrailingZeros(~(shown >>> run));
            shown &= -1 << next;
            int a = start(rows, o, from + run), b = start(rows, o, from + next);
            if (a == b) continue;
            if (end != 0 && a - end > GAP) {
                pass.add(first, end - first, at, 1);
                end = 0;
            }
            if (end == 0) first = a;
            end = b;
        }
        if (end != 0) pass.add(first, end - first, at, 1);
    }

    private static int start(int[] rows, int o, int run) {
        return rows[o + (run >> 1)] >>> (run << 4) & 0xffff;
    }

    private static int faces(VisibleSections view, int[] rows, int o) {
        return QuadFacing.visible(
                (float) (view.eyeX - rows[o]),
                (float) (view.eyeY - rows[o + 1]),
                (float) (view.eyeZ - rows[o + 2]),
                rows[o + VisibleSections.BOX],
                rows[o + VisibleSections.BOX + 1]);
    }

    private void build(VisibleSections view, boolean culls, boolean probing) {
        // Runs may only be skipped if the rasterizer would drop them as well.
        culls &= view.oneEye;
        boolean ahead = layered && view.ordered, same = version == view.version && single == culls && nearest == ahead;
        // Lists made for the tests leave out what is hidden until a test finds it, so they only do for more tests.
        if (tested && !probing) same = false;
        tested = probing;
        // What the GPU reports back changes from frame to frame.
        if (same && !probing) return;
        version = view.version;
        single = culls;
        nearest = ahead;
        rebuilds++;
        solid.clear();
        cut.clear();
        hidden.clear();
        boxes = told = groups = members = 0;
        round++;
        int[] vSol = view.visibleSolid, rows = view.rows;
        long[] seen = this.seen;
        int sCount = view.solidCount;
        solid.sections = sCount;
        int lowX = this.lowX, lowZ = this.lowZ, wide = this.wide;
        boolean smallGrid = view.width() <= 64;
        for (int i = 0; i < sCount; i++) {
            int slot = vSol[i];
            int o = VisibleSections.FIRST + slot * VisibleSections.ROW,
                    sx = rows[o],
                    sy = rows[o + 1],
                    sz = rows[o + 2];
            long pb = box(rows, o);
            // Close to it, or without an extent.
            int faces = pb >= 0 ? QuadFacing.ALL : faces(view, rows, o);
            boolean here = !probing || faces == QuadFacing.ALL;
            int at = rows[o + VisibleSections.AT] | (((sz >> 9) - lowZ) * wide + (sx >> 9) - lowX) << 26;
            if (!here
                    && (seen[slot >> 6] >>> slot & 1) == 0
                    && gather(sx, sy, sz, slot, pb, smallGrid, at, rows[o + VisibleSections.QUADS])) continue;
            shown(view, rows, o, slot, at, culls ? faces : QuadFacing.ALL);
            // Look again now and then whether visible sections still are.
            if (here || (slot + turn & 7) != 0 || boxes + groups == BOXES) continue;
            answers(slot);
            boxPacked(view, pb, sx, sy, sz, 0, 0, 0, boxes);
        }
        for (int g = 0; g < groups; g++) {
            int go = g * 6;
            int x0 = reach[go],
                    y0 = reach[go + 1],
                    z0 = reach[go + 2],
                    x1 = reach[go + 3],
                    y1 = reach[go + 4],
                    z1 = reach[go + 5];
            // The camera can be in the box around them without being close to any of them.
            boolean here = close(view, x0, y0, z0, x1, y1, z1);
            int first = hidden.n;
            for (int k = head[g]; k >= 0; k = nextOf[k]) {
                int slot = slotOf[k];
                if (here) {
                    int o = VisibleSections.FIRST + slot * VisibleSections.ROW;
                    shown(
                            view,
                            rows,
                            o,
                            slot,
                            atOf[k],
                            culls && rows[o + VisibleSections.BOX + 1] < 0 ? faces(view, rows, o) : QuadFacing.ALL);
                } else {
                    hidden.add(0, quadsOf[k], atOf[k], 0);
                    answers(slot);
                }
            }
            if (!here) boxSpan(view, x0, y0, z0, x1, y1, z1, first, hidden.n - first, 0, boxes);
        }
        if (same) return;
        water.clear();
        folded.clear();
        lakes = 0;
        // Furthest first, as blending wants it. But BTA usually draws only the depth first, so that
        // no more than one layer shows. The nearest layer that comes first has the same effect.
        // Only sections that can cover parts of themselves still need to draw that depth.
        int[] vWat = view.visibleWater, atX = view.atX, atZ = view.atZ, addr = view.address;
        MeshPacket[] parts = view.parts;
        int wCount = view.waterCount;
        long[] wBox = view.waterBox;
        water.sections = wCount;
        for (int i = 0; i < wCount; i++) {
            int slot = vWat[nearest ? i : wCount - 1 - i];
            var packet = parts[slot * 2 + 1];
            int sx = atX[slot], sz = atZ[slot];
            int at = addr[slot * 2 + 1] | (((sz >> 9) - lowZ) * wide + (sx >> 9) - lowX) << 26 | packet.flags;
            if (wBox[slot] != 0 && packet.quads <= DrawPipelines.QUADS) {
                if (lake.length < lakes * 3 + 3) lake = Arrays.copyOf(lake, lake.length * 2);
                lake[lakes * 3] = slot;
                lake[lakes * 3 + 1] = water.n;
                lake[lakes++ * 3 + 2] = nearest && packet.flat ? -1 : folded.n;
            }
            water.add(0, packet.quads, at, 1);
            if (!nearest || !packet.flat) folded.add(0, packet.quads, at, 1);
        }
    }

    // ---- Holes in the pictures of blocks.

    @Override
    public boolean greedy() {
        return TerrainShaders.greedyReady() && atlasCols > 0;
    }

    private AtlasTransparency holes;
    private int atlasCols, atlasRows;

    int atlasCols() {
        return atlasCols;
    }

    int atlasRows() {
        return atlasRows;
    }

    boolean atlasMips() {
        var image = atlas("color");
        return image != null && image.min >= 9984 && Math.min(image.max, image.levels - 1) > image.base;
    }

    @Override
    public AtlasTransparency holes() {
        var image = atlas("color");
        if (image == null || image.cover == null) {
            atlasCols = atlasRows = 0;
            return holes = null;
        }
        var em = atlas("emissive");
        var mk = atlas("maskColor");
        var result = image.cover.holes(em == null ? null : em.cover, mk == null ? null : mk.cover);
        for (var moving :
                Minecraft.getMinecraft().textureManager.dynamicTextures.values()) {
            var at = moving.targetTexture;
            if (at.parentAtlas == TextureRegistry.worldAtlas) result.add(at.iconX, at.iconY, at.width, at.height);
        }
        atlasCols = atlasRows = 0;
        int tile = detectTileSize(TextureRegistry.worldAtlas);
        if (tile > 0 && image.w % tile == 0 && image.h % tile == 0) {
            int cols = image.w / tile, rows = image.h / tile;
            if (cols <= 64 && rows <= 32) {
                result.cols = atlasCols = cols;
                result.rows = atlasRows = rows;
            }
        }
        return holes = result;
    }

    private static int detectTileSize(AtlasStitcher wa) {
        int[] counts = new int[8]; // 16, 32, 64, 128, 256, 512, 1024, 2048
        for (var ic : wa.iconMap.values()) {
            int s = ic.width;
            if (s == ic.height
                    && s >= 16
                    && (s & (s - 1)) == 0
                    && (ic.iconX & (s - 1)) == 0
                    && (ic.iconY & (s - 1)) == 0) {
                int idx = Integer.numberOfTrailingZeros(s) - 4;
                if (idx >= 0 && idx < counts.length) counts[idx]++;
            }
        }
        int best = 0, bestCount = 0;
        for (int i = 0; i < counts.length; i++)
            if (counts[i] > bestCount) {
                bestCount = counts[i];
                best = 16 << i;
            }
        return best;
    }

    private static VulkanTexture atlas(String layer) {
        var texture = TextureRegistry.worldAtlas.layerTextureMap.get(layer);
        return texture == null ? null : OpenGlOnVulkan.images.get(texture.id());
    }

    boolean flagsValid() {
        return holes != null && !holes.stale;
    }
    /** Whether alpha comes from the picture alone. */
    boolean whole(VulkanTexture light) {
        return holes != null
                && !holes.stale
                && TerrainShaders.opaque
                && light != null
                && light.cover != null
                && light.cover.solid;
    }

    // ---- Sections behind others. First comes what recent frames could see. Then
    // the boxes of all other sections are tested against that, on the GPU, and
    // only those with a visible pixel are drawn. Nothing depends on old results
    // but the order, so nothing can be missing.

    private static final int BOXES = 5461;
    private static final boolean PROBE = !Boolean.getBoolean("btaopt.disable.probes");
    /** One bit per slot. */
    private long[] seen = new long[0];

    private boolean[] waterSeen = new boolean[0];
    private final int[] box = new int[BOXES * OcclusionProbe.WORDS], flagWords = new int[(BOXES + 31) >> 5];
    private static final int[] ZERO_FLAGS = new int[(BOXES + 31) >> 5];
    private int boxes, turn;
    private final int[][] asked = new int[4][];
    private final int[] askedLen = new int[4], askedWords = new int[4];

    private static boolean closePacked(VisibleSections view, int x, int y, int z, long pb) {
        double ex = view.eyeX, ey = view.eyeY, ez = view.eyeZ;
        return ex > x + (byte) pb - 1
                && ey > y + (byte) (pb >> 8) - 1
                && ez > z + (byte) (pb >> 16) - 1
                && ex < x + (byte) (pb >> 24) + 1
                && ey < y + (byte) (pb >> 32) + 1
                && ez < z + (byte) (pb >> 40) + 1;
    }

    private static boolean close(VisibleSections view, int x0, int y0, int z0, int x1, int y1, int z1) {
        double x = view.eyeX, y = view.eyeY, z = view.eyeZ;
        return x > x0 - 1 && y > y0 - 1 && z > z0 - 1 && x < x1 + 1 && y < y1 + 1 && z < z1 + 1;
    }

    private static int side(double eye, int low, int high) {
        return eye < low ? 1 : eye > high ? 2 : 0;
    }

    // Hidden sections are tested in groups of up to eight. All of a group is drawn
    // if any pixel of the box around it shows, and asked about one by one from then on.
    private static final int GROUPS = 1 << 15;
    private final int[] mine = new int[GROUPS],
            since = new int[GROUPS],
            head = new int[BOXES],
            reach = new int[BOXES * 6];
    private int[] link = new int[0];
    private int groups, round;

    // Sections of all groups, in the order they were found.
    private int[] slotOf = new int[1024], atOf = new int[1024], quadsOf = new int[1024], nextOf = new int[1024];
    private int members;

    /** False if there is no box left to test it with, so that it has to be drawn. */
    private boolean gather(int x, int y, int z, int slot, long pb, boolean smallGrid, int at, int quads) {
        int key = smallGrid
                ? (x >> 5 & 31) << 8 | (z >> 5 & 31) << 3 | y >> 5 & 7
                : (x >> 5 & 63) << 9 | (z >> 5 & 63) << 3 | y >> 5 & 7;
        int g = mine[key];
        int bx0 = x + (byte) pb, by0 = y + (byte) (pb >> 8), bz0 = z + (byte) (pb >> 16);
        int bx1 = x + (byte) (pb >> 24), by1 = y + (byte) (pb >> 32), bz1 = z + (byte) (pb >> 40);
        if (since[key] != round) {
            if (boxes + groups == BOXES) return false;
            since[key] = round;
            g = mine[key] = groups++;
            head[g] = -1;
            int go = g * 6;
            reach[go] = bx0;
            reach[go + 1] = by0;
            reach[go + 2] = bz0;
            reach[go + 3] = bx1;
            reach[go + 4] = by1;
            reach[go + 5] = bz1;
        } else {
            int go = g * 6;
            reach[go] = Math.min(reach[go], bx0);
            reach[go + 1] = Math.min(reach[go + 1], by0);
            reach[go + 2] = Math.min(reach[go + 2], bz0);
            reach[go + 3] = Math.max(reach[go + 3], bx1);
            reach[go + 4] = Math.max(reach[go + 4], by1);
            reach[go + 5] = Math.max(reach[go + 5], bz1);
        }
        int k = members++;
        if (k == slotOf.length) {
            slotOf = Arrays.copyOf(slotOf, k * 2);
            atOf = Arrays.copyOf(atOf, k * 2);
            quadsOf = Arrays.copyOf(quadsOf, k * 2);
            nextOf = Arrays.copyOf(nextOf, k * 2);
        }
        slotOf[k] = slot;
        atOf[k] = at;
        quadsOf[k] = quads;
        nextOf[k] = head[g];
        head[g] = k;
        return true;
    }

    /** Sections whose fate the next box tells, as pairs of section and box. */
    private int[] tells = new int[2048];

    private int told;

    private void answers(int slot) {
        if (told * 2 == tells.length) tells = Arrays.copyOf(tells, told * 4);
        tells[told * 2] = slot;
        tells[told++ * 2 + 1] = boxes;
    }

    /** Water that nothing solid hides: section, command, and command that only draws depth or -1. */
    private int[] lake = new int[3 * 256];

    private int lakes;

    private void boxPacked(
            VisibleSections view, long pb, int x, int y, int z, int first, int count, int second, int bit) {
        int b0 = (byte) pb, b1 = (byte) (pb >> 8), b2 = (byte) (pb >> 16);
        boxSpan(
                view,
                x + b0,
                y + b1,
                z + b2,
                x + (byte) (pb >> 24),
                y + (byte) (pb >> 32),
                z + (byte) (pb >> 40),
                first,
                count,
                second,
                bit);
    }

    private void boxSpan(
            VisibleSections view,
            int x,
            int y,
            int z,
            int x1,
            int y1,
            int z1,
            int first,
            int count,
            int second,
            int bit) {
        int i = boxes * OcclusionProbe.WORDS, w = x1 - x, h = y1 - y, d = z1 - z;
        box[i] = Float.floatToRawIntBits(x - originX);
        box[i + 1] = Float.floatToRawIntBits(y - originY);
        box[i + 2] = Float.floatToRawIntBits(z - originZ);
        box[i + 3] = w
                | h << 8
                | d << 16
                | (side(view.eyeX, x, x1) | side(view.eyeY, y, y1) << 2 | side(view.eyeZ, z, z1) << 4) << 24;
        box[i + 4] = first;
        box[i + 5] = count;
        box[i + 6] = bit;
        box[i + 7] = second;
        boxes++;
    }

    // The search and the command lists are made by the thread that records the
    // draws, while the game thread goes on with the rest of the frame. Whatever
    // changes the view on the game thread waits for that first.
    private final Matrix4f projection = new Matrix4f(), base = new Matrix4f();
    private double x, y, z;
    private boolean sealed, culls;
    private VulkanDevice.Buffer[] lists = new VulkanDevice.Buffer[0];
    private IntBuffer[] listInts = new IntBuffer[0];
    private final long[][] written = new long[2][];
    private VulkanDevice.Buffer list;
    private IntBuffer listInt;
    int which;
    private int listRoom = 16384;
    private volatile int wantRoom = 16384;
    private int room, originX, originY, originZ;
    private long colour, deep, pipeline, whole, hiddenPipe, probe;
    private int placed;
    private int across, down;

    /** What the solid pass draws to, and with. The last one is 0 if boxes cannot be tested. */
    void target(OpenGlOnVulkan.Target target, long pipeline, long whole, long hiddenPipe, long probe) {
        this.whole = whole;
        this.hiddenPipe = hiddenPipe;
        colour = target.rgba == null ? 0 : target.rgba.target;
        placed = target.rgba == null ? 0 : target.rgba.layout;
        deep = target.z == null ? 0 : target.z.target;
        across = target.rgba == null ? 0 : target.rgba.w;
        down = target.rgba == null ? 0 : target.rgba.h;
        this.pipeline = pipeline;
        this.probe = probe;
    }

    /** Space for this frame's commands. Belongs to the submission that is being recorded. */
    void claim() {
        var view = VisibleSections.MAIN;
        which = gpu.frame();
        drained = false;
        if (lists.length <= which) {
            lists = Arrays.copyOf(lists, which + 1);
            listInts = Arrays.copyOf(listInts, which + 1);
            for (int i = 0; i < 2; i++)
                written[i] = Arrays.copyOf(written[i] == null ? new long[0] : written[i], which + 1);
        }
        room = listRoom;
        flagsAt = room * 10 + BOXES * OcclusionProbe.WORDS;
        countAt = flagsAt + ((BOXES + 31) >> 5) + 1;
        compactAt = countAt + 1;
        waterCountAt = compactAt + room * 5;
        waterCompactAt = waterCountAt + 1;
        waterRoom = Math.min(room, 8192);
        int size = (waterCompactAt + waterRoom * 5) * 4;
        list = lists[which];
        if (list == null || list.length < size) {
            var old = list;
            if (old != null) gpu.slot.retired.add(old::free);
            list = lists[which] = gpu.drawBuffer(size, "btaopt.localLists");
            listInts[which] =
                    list.mapped.duplicate().order(ByteOrder.nativeOrder()).asIntBuffer();
            written[0][which] = written[1][which] = -1;
            askedLen[which] = 0;
        }
        listInt = listInts[which];
        int slots = view.atX.length;
        if (waterSeen.length != slots) {
            seen = new long[slots + 63 >> 6];
            waterSeen = new boolean[slots];
            link = new int[slots];
            Arrays.fill(askedLen, 0);
        }
        // This submission was waited for, so its answers are complete.
        // Bulk-copy the small flag bitset once instead of uncached WC reads per slot.
        int len = askedLen[which];
        if (len == 0) return;
        askedLen[which] = 0;
        int[] tested = asked[which];
        int wc = askedWords[which];
        listInt.get(flagsAt, flagWords, 0, wc);
        for (int i = 0; i < len; i += 2) {
            int s = tested[i], bit = tested[i + 1];
            boolean hit = (flagWords[bit >> 5] >>> bit & 1) != 0;
            if (s < 0) waterSeen[~s] = hit;
            else if (hit) seen[s >> 6] |= 1L << s;
            else seen[s >> 6] &= ~(1L << s);
        }
    }

    private int flagsAt, countAt, compactAt, waterCountAt, waterCompactAt, waterRoom;

    int countAt() {
        return listRoom * 10 + BOXES * OcclusionProbe.WORDS + ((BOXES + 31) >> 5) + 1;
    }

    int compactAt() {
        return countAt() + 1;
    }

    int waterCountAt() {
        return compactAt() + listRoom * 5;
    }

    int waterCompactAt() {
        return waterCountAt() + 1;
    }

    private void put(int[] from, int words, int at) {
        listInt.put(at, from, 0, words);
    }

    private long finding, listing;
    private static final boolean EVERY = VisibleSections.MAIN.all;

    private void search(boolean probing) {
        var view = VisibleSections.MAIN;
        long from = System.nanoTime();
        if (VulkanDevice.PROFILE) view.all = EVERY != FrameStats.other("walls");
        view.update(projection, base, x, y, z, sealed);
        long found = System.nanoTime();
        turn++;
        build(view, culls, probing && view.oneEye);
        finding += found - from;
        listing += System.nanoTime() - found;
    }

    /** Called while recording. Starts with the solid pass. */
    void record(VkCommandBuffer cmd, int kind) {
        if (kind == 0) solid(cmd);
        else {
            int n = Math.min(water.n, room), m = Math.min(folded.n, room - n), at = room * 5;
            if (!drained && written[1][which] != water.version) {
                written[1][which] = water.version;
                put(water.list, n * 5, at);
                put(folded.list, m * 5, at + n * 5);
            }
            if (kind == WATER && waterCompacted) {
                if (n == 0) return;
                commands += n;
                quads += water.quads;
                vkCmdDrawIndexedIndirectCount(cmd, list.id, waterCompactAt * 4L, list.id, waterCountAt * 4L, n, 20);
                return;
            }
            if (kind == FOLDED) {
                at += n * 5;
                n = m;
            }
            if (n == 0) return;
            commands += n;
            quads += (kind == FOLDED ? folded : water).quads;
            vkCmdDrawIndexedIndirect(cmd, list.id, at * 4L, n, 20);
        }
    }

    private void solid(VkCommandBuffer cmd) {
        boolean probing = PROBE && probe != 0 && !(VulkanDevice.PROFILE && FrameStats.without("probes"));
        search(probing);
        int needCmds = Math.max(solid.n + cut.n + hidden.n, water.n + folded.n);
        if (needCmds > room) {
            int nextRoom = room;
            while (nextRoom < needCmds) nextRoom *= 2;
            wantRoom = Math.max(wantRoom, nextRoom);
        }
        int k = Math.min(solid.n, room), n = k + Math.min(cut.n, room - k), m = Math.min(hidden.n, room - n);
        if (boxes != 0 || written[0][which] != solid.version) {
            written[0][which] = solid.version;
            put(solid.list, k * 5, 0);
            put(cut.list, (n - k) * 5, k * 5);
        }
        long cur = pipeline;
        if (k != 0) {
            if (whole != cur) {
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, whole);
                cur = whole;
            }
            vkCmdDrawIndexedIndirect(cmd, list.id, 0, k, 20);
        }
        // What has holes, once most of what hides it is there.
        if (n != k) {
            if (pipeline != cur) {
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
                cur = pipeline;
            }
            vkCmdDrawIndexedIndirect(cmd, list.id, k * 20L, n - k, 20);
        }
        int asking = boxes;
        waterCompacted = false;
        if (probing) lakes();
        commands += n + m;
        quads += solid.quads + cut.quads + hidden.quads;
        cuts += cut.quads;
        cutDraws += cut.n;
        late += hidden.quads;
        if (boxes == 0) {
            if (cur != pipeline) vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            return;
        }
        tests += boxes;
        put(hidden.list, m * 5, n * 5);
        boolean compact = gpu.indirectCount && m > 0;
        if (compact) list.mapped.putInt(countAt * 4, 0);
        for (int i = 0; i < asking; i++) {
            int cnt = box[i * OcclusionProbe.WORDS + 5];
            if (compact && cnt > 0) {
                // Start of first 5-word command; high bit tells Probe to compact into compactAt.
                box[i * OcclusionProbe.WORDS + 4] = (n + box[i * OcclusionProbe.WORDS + 4]) * 5;
                box[i * OcclusionProbe.WORDS + 5] = cnt | 0x80000000;
            } else {
                // Behind the commands that are drawn in any case.
                box[i * OcclusionProbe.WORDS + 4] = (n + box[i * OcclusionProbe.WORDS + 4]) * 5 + 1;
            }
            box[i * OcclusionProbe.WORDS + 6] = flagsAt * 32 + i;
        }
        for (int i = asking; i < boxes; i++) {
            box[i * OcclusionProbe.WORDS + 6] = flagsAt * 32 + i;
        }
        put(box, boxes * OcclusionProbe.WORDS, room * 10);
        int wc = (boxes + 31) >> 5;
        listInt.put(flagsAt, ZERO_FLAGS, 0, wc);
        int needTells = told * 2;
        int[] dst = asked[which];
        if (dst == null || dst.length < needTells) asked[which] = dst = new int[Math.max(needTells, 2048)];
        System.arraycopy(tells, 0, dst, 0, needTells);
        askedLen[which] = needTells;
        askedWords[which] = wc;
        try (var stack = MemoryStack.stackPush()) {
            var info = VkDescriptorBufferInfo.calloc(1, stack);
            info.get(0).set(list.id, 0, VK_WHOLE_SIZE);
            var set = VkWriteDescriptorSet.calloc(1, stack);
            set.get(0)
                    .sType$Default()
                    .dstBinding(13)
                    .descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .pBufferInfo(info);
            KHRPushDescriptor.vkCmdPushDescriptorSetKHR(
                    cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, OpenGlOnVulkan.pipe.layout, 0, set);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, probe);
            vkCmdDrawIndexed(cmd, boxes * 18, 1, 0, 0, room * 10);
            vkCmdEndRendering(cmd);
            var barrier = VkMemoryBarrier.calloc(1, stack);
            barrier.get(0)
                    .sType$Default()
                    .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_INDIRECT_COMMAND_READ_BIT | VK_ACCESS_HOST_READ_BIT);
            vkCmdPipelineBarrier(
                    cmd,
                    VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                    VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT | VK_PIPELINE_STAGE_HOST_BIT,
                    0,
                    barrier,
                    null,
                    null);
            var again = VkRenderingInfo.calloc(stack).sType$Default().layerCount(1);
            again.renderArea().extent().set(across, down);
            var c = VkRenderingAttachmentInfo.calloc(1, stack);
            c.get(0)
                    .sType$Default()
                    .imageView(colour)
                    .imageLayout(placed)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_LOAD)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
            var d = VkRenderingAttachmentInfo.calloc(stack)
                    .sType$Default()
                    .imageView(deep)
                    .imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_LOAD)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
            vkCmdBeginRendering(cmd, again.pColorAttachments(c).pDepthAttachment(d));
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, hiddenPipe);
        }
        if (m != 0) {
            if (compact) vkCmdDrawIndexedIndirectCount(cmd, list.id, compactAt * 4L, list.id, countAt * 4L, m, 20);
            else vkCmdDrawIndexedIndirect(cmd, list.id, n * 20L, m, 20);
        }
        if (hiddenPipe != pipeline) vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
    }

    private int[] waterVis = new int[5 * 256], waterHid = new int[5 * 256], lakeCmd = new int[0];
    private boolean waterCompacted;

    /** Water is only drawn where a pixel of its box shows. Visible water is retested periodically; hidden flat water is grouped 2x2x2 and GPU-compacted. */
    private void lakes() {
        waterCompacted = false;
        var view = VisibleSections.MAIN;
        int n = Math.min(water.n, room), m = Math.min(folded.n, room - n), at = room * 5;
        if (lakes == 0 || n < water.n || m < folded.n) return;
        drained = true;
        written[1][which] = -1;
        int[] wl = water.list, fl = folded.list, atX = view.atX, atY = view.atY, atZ = view.atZ;
        long[] wBox = view.waterBox;
        boolean[] wSeen = this.waterSeen;
        if (nearest && gpu.indirectCount && lakes == n && n <= waterRoom) {
            if (waterVis.length < n * 5) waterVis = new int[n * 5];
            if (waterHid.length < n * 5) waterHid = new int[n * 5];
            if (lakeCmd.length < view.atX.length) lakeCmd = new int[view.atX.length];
            int visN = 0, hidN = 0;
            round++;
            int wGroups = 0;
            boolean smallGrid = view.width() <= 64;
            for (int i = 0; i < lakes * 3; i += 3) {
                int slot = lake[i], wi = lake[i + 1], fi = lake[i + 2];
                long pb = wBox[slot];
                int sx = atX[slot], sy = atY[slot], sz = atZ[slot];
                if (boxes + wGroups >= BOXES || closePacked(view, sx, sy, sz, pb)) {
                    System.arraycopy(wl, wi * 5, waterVis, visN * 5, 5);
                    waterVis[visN * 5 + 1] = 1;
                    visN++;
                    if (fi >= 0) fl[fi * 5 + 1] = 1;
                    continue;
                }
                if (wSeen[slot]) {
                    System.arraycopy(wl, wi * 5, waterVis, visN * 5, 5);
                    waterVis[visN * 5 + 1] = 1;
                    visN++;
                    if (fi >= 0) fl[fi * 5 + 1] = 1;
                    if ((slot + turn & 7) != 0) continue;
                    answers(~slot);
                    boxPacked(view, pb, sx, sy, sz, 0, 0, 0, boxes);
                    continue;
                }
                if (fi >= 0) {
                    // Non-flat hidden water (~3 sections): individual box updates both waterCompact and folded.
                    int dst = hidN++;
                    System.arraycopy(wl, wi * 5, waterHid, dst * 5, 5);
                    fl[fi * 5 + 1] = 0;
                    answers(~slot);
                    boxPacked(view, pb, sx, sy, sz, at + dst * 5, 1 | 0x40000000, at + (n + fi) * 5 + 1, boxes);
                    continue;
                }
                // Flat hidden water: group in 2x2x2 blocks to cut probe boxes ~4x.
                int key = smallGrid
                        ? (sx >> 5 & 31) << 8 | (sz >> 5 & 31) << 3 | sy >> 5 & 7
                        : (sx >> 5 & 63) << 9 | (sz >> 5 & 63) << 3 | sy >> 5 & 7;
                int g = mine[key];
                int bx0 = sx + (byte) pb, by0 = sy + (byte) (pb >> 8), bz0 = sz + (byte) (pb >> 16);
                int bx1 = sx + (byte) (pb >> 24), by1 = sy + (byte) (pb >> 32), bz1 = sz + (byte) (pb >> 40);
                if (since[key] != round) {
                    since[key] = round;
                    g = mine[key] = wGroups++;
                    head[g] = -1;
                    int go = g * 6;
                    reach[go] = bx0;
                    reach[go + 1] = by0;
                    reach[go + 2] = bz0;
                    reach[go + 3] = bx1;
                    reach[go + 4] = by1;
                    reach[go + 5] = bz1;
                } else {
                    int go = g * 6;
                    if (bx0 < reach[go]) reach[go] = bx0;
                    if (by0 < reach[go + 1]) reach[go + 1] = by0;
                    if (bz0 < reach[go + 2]) reach[go + 2] = bz0;
                    if (bx1 > reach[go + 3]) reach[go + 3] = bx1;
                    if (by1 > reach[go + 4]) reach[go + 4] = by1;
                    if (bz1 > reach[go + 5]) reach[go + 5] = bz1;
                }
                lakeCmd[slot] = wi;
                link[slot] = head[g];
                head[g] = slot;
            }
            for (int g = 0; g < wGroups; g++) {
                int go = g * 6;
                int x0 = reach[go],
                        y0 = reach[go + 1],
                        z0 = reach[go + 2],
                        x1 = reach[go + 3],
                        y1 = reach[go + 4],
                        z1 = reach[go + 5];
                if (close(view, x0, y0, z0, x1, y1, z1)) {
                    for (int slot = head[g]; slot >= 0; slot = link[slot]) {
                        System.arraycopy(wl, lakeCmd[slot] * 5, waterVis, visN * 5, 5);
                        waterVis[visN * 5 + 1] = 1;
                        visN++;
                    }
                    continue;
                }
                int first = hidN;
                for (int slot = head[g]; slot >= 0; slot = link[slot]) {
                    System.arraycopy(wl, lakeCmd[slot] * 5, waterHid, hidN * 5, 5);
                    hidN++;
                    answers(~slot);
                }
                boxSpan(view, x0, y0, z0, x1, y1, z1, at + first * 5, (hidN - first) | 0x40000000, 0, boxes);
            }
            list.mapped.putInt(waterCountAt * 4, visN);
            if (visN > 0) put(waterVis, visN * 5, waterCompactAt);
            if (hidN > 0) put(waterHid, hidN * 5, at);
            if (m > 0) put(fl, m * 5, at + n * 5);
            waterCompacted = true;
            return;
        }
        // Fallback path (non-nearest or without indirectCount): zero hidden lakes in CPU arrays before sequential
        // upload.
        for (int i = 0; i < lakes * 3; i += 3) {
            int slot = lake[i], wi = lake[i + 1], fi = lake[i + 2];
            long pb = wBox[slot];
            int sx = atX[slot], sy = atY[slot], sz = atZ[slot];
            if (boxes >= BOXES || closePacked(view, sx, sy, sz, pb)) {
                wl[wi * 5 + 1] = 1;
                if (fi >= 0) fl[fi * 5 + 1] = 1;
                continue;
            }
            if (wSeen[slot]) {
                wl[wi * 5 + 1] = 1;
                if (fi >= 0) fl[fi * 5 + 1] = 1;
                if ((slot + turn & 7) != 0) continue;
                answers(~slot);
                boxPacked(view, pb, sx, sy, sz, 0, 0, 0, boxes);
                continue;
            }
            wl[wi * 5 + 1] = 0;
            int second = 0;
            if (fi >= 0) {
                fl[fi * 5 + 1] = 0;
                second = at + (n + fi) * 5 + 1;
            }
            answers(~slot);
            boxPacked(view, pb, sx, sy, sz, at + wi * 5 + 1, 1, second, boxes);
        }
        put(wl, n * 5, at);
        put(fl, m * 5, at + n * 5);
    }
    /** This submission's commands for water wait for the tests. */
    private boolean drained;

    private long late, tests, cuts, cutDraws;

    private int[] part = new int[0];

    /** Added to the number of a face in a packet with merged quads. {@link MeshPacketShader} has the same. */
    private static final int FACES = 1 << 26;
    /** Whole packets, with every face for itself. */
    private final Pass faces = new Pass();

    private void whole(Pass pass, VisibleSections view, int slot, int kind) {
        var packet = view.parts[slot * 2 + kind];
        if (packet == null) return;
        int at = instance(view, slot, kind, packet);
        if (packet.faces == packet.quads) pass.add(0, packet.quads, at, 1);
        else pass.add(FACES, packet.faces, at + packet.index(), 1);
    }

    /**
     * What the camera sees without any of the shortcuts, for BTA's shader. That cannot draw merged
     * quads, and the lists for ours leave out what the tests on the GPU have yet to find.
     */
    private int plain(int kind, Vector3d camera) {
        var view = VisibleSections.MAIN;
        faces.clear();
        if (kind == 0) for (int i = 0; i < view.solidCount; i++) whole(faces, view, view.visibleSolid[i], 0);
        // Furthest first.
        else for (int i = view.waterCount - 1; i >= 0; i--) whole(faces, view, view.visibleWater[i], 1);
        (kind == 0 ? solid : water).sections = kind == 0 ? view.solidCount : view.waterCount;
        return plain(faces, camera);
    }

    /** With BTA's shader, or another one in its place, which has one matrix per region. */
    private int plain(Pass pass, Vector3d camera) {
        int calls = 0;
        if (part.length < pass.list.length) part = new int[pass.list.length];
        for (int k = 0; k < REGIONS; k++) {
            int n = 0;
            for (int i = 0; i < pass.n * 5; i += 5)
                if ((pass.list[i + 4] >>> 26 & REGIONS - 1) == k) {
                    System.arraycopy(pass.list, i, part, n, 5);
                    n += 5;
                }
            if (n == 0) continue;
            GLRenderer.pushFrame();
            GLRenderer.modelM4f().translate((float) ((k % wide + lowX << 9) - camera.x), (float) -camera.y, (float)
                    ((k / wide + lowZ << 9) - camera.z));
            GLRenderer.globalSetUniforms(Shaders.TERRAIN);
            OpenGlOnVulkan.pipe.terrain(buffer.id, part, n / 5);
            commands += n / 5;
            GLRenderer.popFrame();
            calls++;
        }
        quads += pass.quads;
        return calls;
    }

    /** Find and draw what the camera sees. Returns the number of draw calls. */
    public static int solid(World world, Vector3d camera) {
        var t = OpenGlOnVulkan.ground;
        var view = VisibleSections.MAIN;
        view.settle();
        if (t.wantRoom > t.listRoom) t.listRoom = t.wantRoom;
        t.frames++;
        t.lowX = view.firstX() >> 5;
        t.lowZ = view.firstZ() >> 5;
        t.wide = (view.firstX() + view.width() - 1 >> 5) - t.lowX + 1;
        GLRenderer.viewM4f().mul(GLRenderer.modelM4f(), t.base);
        t.projection.set(GLRenderer.projectionM4f());
        t.x = camera.x;
        t.y = camera.y;
        t.z = camera.z;
        t.originX = (int) Math.floor(camera.x);
        t.originY = (int) Math.floor(camera.y);
        t.originZ = (int) Math.floor(camera.z);
        t.sealed = VisibleSections.buried(world, camera.x, camera.y, camera.z);
        t.layered = GameSettings.TRANSPARENCY_DEPTH_CHECK.value;
        t.culls = OpenGlOnVulkan.cull && OpenGlOnVulkan.front == 2305 && OpenGlOnVulkan.face == 1029;
        int calls = 1;
        GLRenderer.globalSetUniforms(Shaders.TERRAIN);
        if (OpenGlOnVulkan.pipe.ground(0, camera)) view.busy(t.wait);
        else {
            view.update(t.projection, t.base, t.x, t.y, t.z, t.sealed);
            calls = t.plain(0, camera);
        }
        if (RendererChoice.AUDIT && t.frames % 16 == 0) t.verify(view, camera);
        return calls;
    }

    private final Runnable wait = () -> OpenGlOnVulkan.pipe.stream.drain();

    static final int SOLID = 0, WATER = 1, FOLDED = 2;

    public static int water(Vector3d camera) {
        GLRenderer.globalSetUniforms(Shaders.TERRAIN);
        boolean depth = OpenGlOnVulkan.mask == 0
                && OpenGlOnVulkan.test
                && OpenGlOnVulkan.writeDepth
                && OpenGlOnVulkan.compare == 515
                && !(VulkanDevice.PROFILE && FrameStats.without("layers"));
        if (OpenGlOnVulkan.pipe.ground(depth ? FOLDED : WATER, camera)) return 1;
        VisibleSections.MAIN.settle();
        return OpenGlOnVulkan.ground.plain(1, camera);
    }

    long buffer() {
        return buffer.id;
    }

    void region(ByteBuffer out, int at, Vector3d camera) {
        for (int k = 0; k < REGIONS; k++)
            out.putFloat(at + 16 * k, (k % wide + lowX << 9) - originX)
                    .putFloat(at + 16 * k + 4, -originY)
                    .putFloat(at + 16 * k + 8, (k / wide + lowZ << 9) - originZ);
    }

    private Pass all;
    private ByteBuffer[] depth;
    private long verified, wrong;

    /** Drawing every stored section on top must not reveal anything. */
    private void verify(VisibleSections view, Vector3d camera) {
        view.settle();
        var z = OpenGlOnVulkan.target(OpenGlOnVulkan.write).z;
        int size = z.w * z.h * 4;
        if (depth == null || depth[0].capacity() != size)
            depth = new ByteBuffer[] {
                ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder()),
                ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
            };
        if (all == null) all = new Pass();
        all.clear();
        for (int slot = 0; slot < view.atX.length; slot++) {
            var packet = view.parts[slot * 2];
            if (packet != null) all.add(0, packet.quads, instance(view, slot, 0, packet), 1);
        }
        z.read(0, 0, 0, z.w, z.h, depth[0].clear());
        if (!OpenGlOnVulkan.pipe.packets(all.list, all.n, camera)) {
            all.clear();
            for (int slot = 0; slot < view.atX.length; slot++) whole(all, view, slot, 0);
            plain(all, camera);
        }
        z.read(0, 0, 0, z.w, z.h, depth[1].clear());
        verified++;
        int bad = 0, at = -1;
        for (int i = 0; i < size; i += 4)
            if (depth[0].getInt(i) != depth[1].getInt(i)) {
                bad++;
                at = i / 4;
            }
        if (bad == 0) return;
        if (wrong++ < 20)
            System.out.println("TERRAIN_HOLE pixels=" + bad + " of=" + size / 4 + " at=" + at % z.w + "," + at / z.w
                    + " depth=" + depth[0].getFloat(at * 4) + ">" + depth[1].getFloat(at * 4) + " eye=" + view.eyeX
                    + "," + view.eyeY + "," + view.eyeZ + " sections=" + view.count);
    }

    /** Visible and stored sections, for the debug screen. */
    public static int shown(int pass) {
        return (pass == 0 ? OpenGlOnVulkan.ground.solid : OpenGlOnVulkan.ground.water).sections;
    }

    String stats() {
        return "TERRAIN uploads=" + uploads + " bytes=" + bytes + " used=" + space.used() + " top=" + space.top()
                + " size=" + buffer.length
                + " mapped=" + (buffer.mapped != null) + " grown=" + grown + " frames=" + frames + " rebuilds="
                + rebuilds
                + " commands=" + (frames == 0 ? 0 : commands / frames) + " quads=" + (frames == 0 ? 0 : quads / frames)
                + " maybe_hidden=" + (frames == 0 ? 0 : late / frames) + " cut_quads="
                + (frames == 0 ? 0 : cuts / frames) + " cut_draws=" + (frames == 0 ? 0 : cutDraws / frames) + " boxes="
                + (frames == 0 ? 0 : tests / frames) + " search_us=" + (frames == 0 ? 0 : finding / frames / 1000)
                + " lists_us=" + (frames == 0 ? 0 : listing / frames / 1000)
                + (RendererChoice.AUDIT ? " verified=" + verified + " wrong=" + wrong : "")
                + VisibleSections.MAIN.stats();
    }
}
