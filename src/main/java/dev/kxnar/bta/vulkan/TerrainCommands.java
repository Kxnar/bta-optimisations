package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.gpu;

import dev.kxnar.bta.mesh.VisibleSections;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

/** What one submission draws of the terrain: lists of draws, boxes to test, and space for the GPU's answers. */
final class TerrainCommands {
    private static final int MIN_INTS = 1 << 17;

    /** Quads without holes, and quads that may have some. */
    final DrawList solid = new DrawList(), cutout = new DrawList();
    /** Sections that are only drawn if a test finds them. */
    final DrawList hidden = new DrawList();
    /** Two draws for each part: for the colours and for the depth. */
    final DrawList water = new DrawList();

    final OcclusionTests tests = new OcclusionTests();

    // The buffer has the lists in the order hidden, water, solid, cutout. After them come the answers and the boxes.

    static final int HIDDEN_START = 0;
    /** Where the other lists start, in draws. */
    int waterStart, solidStart, cutoutStart;
    /** Where the rest starts, in ints. */
    private int answersStart;

    int boxesStart;

    private GpuBuffer buffer;
    private IntBuffer ints = IntBuffer.allocate(0);
    /** The buffer before this one, which the GPU may still read. */
    private GpuBuffer outgrown;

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
    void finish(boolean[] wasSeen) {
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
        answersStart = (cutoutStart + cutout.count) * DrawList.WORDS;
        boxesStart = answersStart + OcclusionTests.ANSWER_WORDS;
        makeRoom(boxesStart + tests.count * OcclusionTests.WORDS);

        ints.clear();
        for (var list : new DrawList[] {hidden, water, solid, cutout}) {
            ints.put(list.words, 0, list.count * DrawList.WORDS);
        }
        ints.put(new int[OcclusionTests.ANSWER_WORDS]);
        ints.put(tests.boxes, 0, tests.count * OcclusionTests.WORDS);
    }

    private void makeRoom(int needed) {
        if (needed <= ints.capacity()) return;
        outgrown = buffer;
        buffer = gpu.memory.createForDraws(Math.max(MIN_INTS, needed * 2) * Integer.BYTES);
        ints = buffer.mapped.duplicate().order(ByteOrder.nativeOrder()).asIntBuffer();
    }
}
