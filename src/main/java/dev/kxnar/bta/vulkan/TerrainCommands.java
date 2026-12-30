package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.gpu;

import dev.kxnar.bta.mesh.VisibleSections;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

/** What one submission draws of the terrain: lists of draws, boxes to test, and space for the GPU's answers. */
final class TerrainCommands {
    private static final int MIN_INTS = 1 << 17;
    private static final int[] ZERO_ANSWERS = new int[OcclusionTests.ANSWER_WORDS];

    /** Quads without holes, and quads that may have some. */
    final DrawList solid = new DrawList(), cutout = new DrawList();
    /** Sections that are only drawn if a test finds them. */
    final DrawList hidden = new DrawList();
    /** Two draws for each part: for the colours and for the depth. */
    final DrawList water = new DrawList();

    final OcclusionTests tests = new OcclusionTests();

    // The buffer begins with the lists hidden, water, solid and cutout. Behind them is space for another list, which
    // the
    // GPU makes of those hidden sections that show after all. Then come the start and length of that list, the answers,
    // and the boxes. The shader for the boxes relies on this order.

    /** Where each list starts, in draws. The hidden sections are at 0. */
    int waterStart, solidStart, cutoutStart, shownStart;

    private static final int SHOWN_LIST_WORDS = 2;
    /** Where the rest starts, in ints. */
    private int answersStart;

    int boxesStart;

    private GpuBuffer buffer;
    private IntBuffer ints = IntBuffer.allocate(0);
    /** The buffer before this one, which the GPU may still read. */
    private GpuBuffer outgrown;

    private int[] zeroShown = new int[0];

    long buffer() {
        return buffer.id;
    }

    void free() {
        if (buffer != null) buffer.free();
        freeOutgrown();
    }

    private void freeOutgrown() {
        if (outgrown != null) outgrown.free();
        outgrown = null;
    }

    /** The GPU is done with the last submission that had these. Takes over what it has found out. */
    void finish(long[] wasSeen) {
        if (tests.count > 0) tests.readAnswers(ints, answersStart, wasSeen);
        clear();
        freeOutgrown();
    }

    void clear() {
        solid.clear();
        cutout.clear();
        hidden.clear();
        water.clear();
        tests.clear();
    }

    void clear(VisibleSections view, TerrainCamera camera) {
        clear();
        tests.setEye(camera, view.eyeX, view.eyeY, view.eyeZ);
    }

    /** Only the water of an earlier submission, whose buffer belongs to that. The answers to its tests are not here. */
    void copyWater(TerrainCommands earlier) {
        water.copyAll(earlier.water);
        upload();
    }

    /** Copies everything to where the GPU can read it. Only once between two calls of {@link #finish}. */
    void upload() {
        waterStart = hidden.count;
        solidStart = waterStart + water.count;
        cutoutStart = solidStart + solid.count;
        shownStart = cutoutStart + cutout.count;
        answersStart = (shownStart + hidden.count) * DrawList.WORDS + SHOWN_LIST_WORDS;
        boxesStart = answersStart + OcclusionTests.ANSWER_WORDS;
        makeRoom(boxesStart + tests.count * OcclusionTests.WORDS);

        ints.clear();
        if (hidden.count > 0) ints.put(hidden.words, 0, hidden.count * DrawList.WORDS);
        if (water.count > 0) ints.put(water.words, 0, water.count * DrawList.WORDS);
        if (solid.count > 0) ints.put(solid.words, 0, solid.count * DrawList.WORDS);
        if (cutout.count > 0) ints.put(cutout.words, 0, cutout.count * DrawList.WORDS);
        // Without a count, the GPU goes through all of this space. A draw of nothing but zeros does nothing.
        int shownWords = hidden.count * DrawList.WORDS;
        if (gpu.canCountDraws) {
            ints.position(ints.position() + shownWords);
        } else if (shownWords > 0) {
            if (zeroShown.length < shownWords) zeroShown = new int[shownWords];
            ints.put(zeroShown, 0, shownWords);
        }
        int shownCount = 0;
        ints.put(shownStart * DrawList.WORDS).put(shownCount);
        ints.put(ZERO_ANSWERS);
        if (tests.count > 0) ints.put(tests.boxes, 0, tests.count * OcclusionTests.WORDS);
    }

    /** Where the number of draws from {@link #shownStart} on is, in bytes. */
    long shownCountOffset() {
        return (answersStart - 1L) * Integer.BYTES;
    }

    private void makeRoom(int needed) {
        if (needed <= ints.capacity()) return;
        outgrown = buffer;
        buffer = gpu.memory.createForDraws(Math.max(MIN_INTS, needed * 2) * Integer.BYTES);
        ints = buffer.mapped.duplicate().order(ByteOrder.nativeOrder()).asIntBuffer();
    }
}
