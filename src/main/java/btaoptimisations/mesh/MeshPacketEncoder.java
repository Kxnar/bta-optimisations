package btaoptimisations.mesh;

import btaoptimisations.texture.TexelBits;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Packs BTA's vertices into a mesh of about a seventh of the size, which terrain_mesh.glsl unpacks.
 *
 * <pre>
 *   The quads, 4 ints each:
 *     0  block position, 10 bits each: x | y << 10 | z << 20, all plus {@link #BLOCK_BIAS}
 *     1  where the template starts, in units of 16 bytes from the start of the mesh
 *     2  shades of the 4 corners, one byte each
 *     3  lights of the 4 corners, one byte each
 *
 *   The templates, 4 corners with 8 ints each:
 *     0  x, y and z within the block, as floats
 *     3  colour
 *     4  normal
 *     5  u and v, as floats
 *     7  flags
 * </pre>
 *
 * <p>The GPU has to end up with exactly the bits that BTA would have sent. So a vertex position is only split into block
 * and rest if adding the two gives the same float again.
 */
final class MeshPacketEncoder {
    /** BTA draws a quad as two triangles with the corners 0 1 2 and 0 2 3. */
    static final int VERTICES_PER_QUAD = 6;

    /** Size of BTA's vertex, and where its parts are. These are all counted in ints. {@link #readCorner} has the details. */
    private static final int VERTEX_INTS = 7, COLOUR = 3, NORMAL = 4, TEXTURE = 5, LIGHT = 6;

    private static final int QUAD_INTS = VERTICES_PER_QUAD * VERTEX_INTS;
    static final int QUAD_BYTES = QUAD_INTS * Integer.BYTES;

    /** Where the four corners are among the six vertices. */
    private static final int[] CORNER_STARTS = {0, VERTEX_INTS, 2 * VERTEX_INTS, 5 * VERTEX_INTS};

    private static final int PACKED_QUAD_INTS = 4, UNIT_BYTES = 16;
    /** Added to block positions so that they are never negative. Some models reach into the sections before this one. */
    private static final int BLOCK_BIAS = 16;

    private static final int BLOCK_BITS = 10, BLOCK_MASK = (1 << BLOCK_BITS) - 1;

    // Flags of a template, the same as in the shader.
    private static final int GLOWS = 1, HAS_MASK = 2;

    /**
     * A run is drawn layer by layer, starting with the blocks closest to the viewer, which hide the ones behind them. There
     * are 16 layers, and one more on each side for models that reach out of the section.
     */
    private static final int LAYERS = 18;

    // The quads of the current section.

    private int[] source = new int[QUAD_INTS * 1024];
    private int[] quads = new int[PACKED_QUAD_INTS * 1024], sorted = new int[PACKED_QUAD_INTS * 1024];
    private short[] buckets = new short[1024];
    private final QuadTemplates templates = new QuadTemplates();
    private AtlasTransparency atlas;
    private final float[] origin = new float[3];
    private final float[] low = new float[3], high = new float[3];
    /**
     * A bucket is one layer of one run. While reading, this counts the quads of each. {@link #findStarts} turns that into
     * where the next quad of the bucket goes.
     */
    private final int[] bucketSizes = new int[MeshPacket.RUNS * LAYERS];

    // The current quad.

    private final float[] positions = new float[12];
    private final int[] template = new int[QuadTemplates.WORDS];

    /**
     * @param vertices as BTA has made them, with positions in a region of 512 blocks
     * @param x,y,z the corner of the section in that region
     * @param sorts whether to sort the quads into runs. Translucent ones have to keep their order.
     */
    MeshPacket encode(ByteBuffer vertices, int x, int y, int z, boolean sorts) {
        int count = vertices.remaining() / QUAD_BYTES;
        if (vertices.remaining() % QUAD_BYTES != 0) throw new IllegalArgumentException("not a list of quads");
        makeRoom(count);
        vertices.slice().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(source, 0, count * QUAD_INTS);
        atlas = AtlasTransparency.current;
        templates.clear();
        origin[0] = x;
        origin[1] = y;
        origin[2] = z;
        Arrays.fill(low, Float.POSITIVE_INFINITY);
        Arrays.fill(high, Float.NEGATIVE_INFINITY);
        Arrays.fill(bucketSizes, 0);
        for (int quad = 0; quad < count; quad++) read(quad, sorts);

        int[] starts = findStarts();
        sort(count);
        templates.addFlags();
        int size = count * PACKED_QUAD_INTS + templates.count * QuadTemplates.WORDS;
        var data = MeshPacketPool.take(size * Integer.BYTES);
        data.asIntBuffer()
                .put(sorted, 0, count * PACKED_QUAD_INTS)
                .put(templates.words, 0, templates.count * QuadTemplates.WORDS);
        boolean isFlat = !sorts && isFlat(count);
        return new MeshPacket(data, size * Integer.BYTES, count, sorts ? starts : null, bounds(), isFlat);
    }

    private void makeRoom(int count) {
        if (buckets.length >= count) return;
        int size = Math.max(count, buckets.length * 2);
        source = new int[size * QUAD_INTS];
        quads = new int[size * PACKED_QUAD_INTS];
        sorted = new int[size * PACKED_QUAD_INTS];
        buckets = new short[size];
    }

    private void read(int quad, boolean sorts) {
        int from = quad * QUAD_INTS;
        if (!isSameVertex(from, from + 3 * VERTEX_INTS)
                || !isSameVertex(from + 2 * VERTEX_INTS, from + 4 * VERTEX_INTS)) {
            throw new IllegalArgumentException("not a quad");
        }
        int blockX = readPositions(from, 0), blockY = readPositions(from, 1), blockZ = readPositions(from, 2);
        int shades = 0, lights = 0;
        for (int corner = 0; corner < 4; corner++) {
            int vertex = from + CORNER_STARTS[corner];
            readCorner(vertex, corner, blockX, blockY, blockZ);
            int light = source[vertex + LIGHT];
            // The int is v v shade light, from the lowest byte up.
            shades |= (light >>> 16 & 255) << corner * Byte.SIZE;
            lights |= (light >>> 24) << corner * Byte.SIZE;
        }
        int number = templates.find(template);
        if (number < 0) number = templates.add(template, sorts ? currentRun() : 0, currentFlags());

        int bucket = sorts ? currentBucket(templates.run(number)) : 0;
        buckets[quad] = (short) bucket;
        bucketSizes[bucket]++;
        int to = quad * PACKED_QUAD_INTS;
        // "+" binds tighter than "<<", which binds tighter than "|".
        quads[to] = blockX + BLOCK_BIAS | blockY + BLOCK_BIAS << BLOCK_BITS | blockZ + BLOCK_BIAS << 2 * BLOCK_BITS;
        quads[to + 1] = number;
        quads[to + 2] = shades;
        quads[to + 3] = lights;
    }

    private boolean isSameVertex(int a, int b) {
        for (int i = 0; i < VERTEX_INTS; i++) if (source[a + i] != source[b + i]) return false;
        return true;
    }

    /**
     * Reads one axis of all corners into {@link #positions}.
     * @return the block that the quad lies in, or 0 if splitting off the block would change a position by rounding
     */
    private int readPositions(int quad, int axis) {
        float lowest = Float.POSITIVE_INFINITY, highest = Float.NEGATIVE_INFINITY;
        for (int corner = 0; corner < 4; corner++) {
            float position = Float.intBitsToFloat(source[quad + CORNER_STARTS[corner] + axis]);
            positions[corner * 3 + axis] = position;
            lowest = Math.min(lowest, position);
            highest = Math.max(highest, position);
        }
        low[axis] = Math.min(low[axis], lowest);
        high[axis] = Math.max(high[axis], highest);
        int block = (int) Math.floor(lowest);
        if (block < -BLOCK_BIAS || block > BLOCK_MASK - BLOCK_BIAS) return 0;
        for (int corner = 0; corner < 4; corner++) {
            float position = positions[corner * 3 + axis];
            boolean isExact = block + (position - block) == position;
            if (!isExact) return 0;
        }
        return block;
    }

    private void readCorner(int vertex, int corner, int blockX, int blockY, int blockZ) {
        int to = corner * QuadTemplates.CORNER_WORDS;
        int colour = source[vertex + COLOUR], normal = source[vertex + NORMAL];
        int texture = source[vertex + TEXTURE], light = source[vertex + LIGHT];
        template[to] = Float.floatToRawIntBits(positions[corner * 3] - blockX);
        template[to + 1] = Float.floatToRawIntBits(positions[corner * 3 + 1] - blockY);
        template[to + 2] = Float.floatToRawIntBits(positions[corner * 3 + 2] - blockZ);
        // Some absolute bastard of a vertex format: after the position come three bytes of colour and three of the
        // normal, so the two texture floats start in the middle of an int. In bytes, with | between the ints:
        //   r g b nx | ny nz u u | u u v v | v v shade light
        template[to + 3] = colour & 0xffffff;
        template[to + 4] = colour >>> 24 | (normal & 0xffff) << 8;
        template[to + 5] = normal >>> 16 | texture << 16;
        template[to + 6] = texture >>> 16 | light << 16;
        template[to + 7] = 0;
    }

    // ---- About the current template.

    private int currentRun() {
        boolean mayHaveHoles = atlas == null || isIn(atlas.holes);
        return QuadFacing.RANK[QuadFacing.of(positions)] + (mayHaveHoles ? QuadFacing.COUNT : 0);
    }

    private int currentFlags() {
        boolean glows = atlas == null || isIn(atlas.glow);
        boolean hasMask = isTinted() && (atlas == null || isIn(atlas.mask));
        return (glows ? GLOWS : 0) | (hasMask ? HAS_MASK : 0);
    }

    private boolean isTinted() {
        for (int corner = 0; corner < QuadTemplates.WORDS; corner += QuadTemplates.CORNER_WORDS) {
            if (template[corner + 3] != 0xffffff) return true;
        }
        return false;
    }

    /** Whether the current template shows any of these texels. */
    private boolean isIn(TexelBits texels) {
        float lowU = Float.POSITIVE_INFINITY, lowV = lowU, highU = Float.NEGATIVE_INFINITY, highV = highU;
        for (int corner = 0; corner < QuadTemplates.WORDS; corner += QuadTemplates.CORNER_WORDS) {
            float u = Float.intBitsToFloat(template[corner + 5]), v = Float.intBitsToFloat(template[corner + 6]);
            lowU = Math.min(lowU, u);
            lowV = Math.min(lowV, v);
            highU = Math.max(highU, u);
            highV = Math.max(highV, v);
        }
        return texels.anyIn(lowU, lowV, highU, highV);
    }

    // ---- Sorting: a counting sort by bucket, which keeps BTA's order within each bucket.

    /** The bucket of the current quad. Lower ones are drawn first. */
    private int currentBucket(int currentRun) {
        int facing = QuadFacing.ORDER[currentRun % QuadFacing.COUNT];
        if (facing == QuadFacing.OTHER) return currentRun * LAYERS;
        int axis = facing >> 1;
        int height = (int) Math.floor(positions[axis] - origin[axis]);
        int layer = Math.max(-1, Math.min(16, height)) + 1;
        boolean highestFirst = (facing & 1) != 0;
        return currentRun * LAYERS + (highestFirst ? LAYERS - 1 - layer : layer);
    }

    /** Turns the sizes of the buckets into their starts. Returns the starts of the runs, and at last the end. */
    private int[] findStarts() {
        int[] starts = new int[MeshPacket.RUNS + 1];
        int next = 0;
        for (int currentBucket = 0; currentBucket < bucketSizes.length; currentBucket++) {
            if (currentBucket % LAYERS == 0) starts[currentBucket / LAYERS] = next;
            int size = bucketSizes[currentBucket];
            bucketSizes[currentBucket] = next;
            next += size;
        }
        starts[MeshPacket.RUNS] = next;
        return starts;
    }

    private void sort(int count) {
        int unitsPerTemplate = QuadTemplates.WORDS * Integer.BYTES / UNIT_BYTES;
        for (int quad = 0; quad < count; quad++) {
            int from = quad * PACKED_QUAD_INTS, to = bucketSizes[buckets[quad]]++ * PACKED_QUAD_INTS;
            sorted[to] = quads[from];
            sorted[to + 1] = count + quads[from + 1] * unitsPerTemplate;
            sorted[to + 2] = quads[from + 2];
            sorted[to + 3] = quads[from + 3];
        }
    }

    // ---- About the whole mesh.

    private long bounds() {
        return MeshBounds.of(
                roundDown(low[0] - origin[0]),
                roundDown(low[1] - origin[1]),
                roundDown(low[2] - origin[2]),
                roundUp(high[0] - origin[0]),
                roundUp(high[1] - origin[1]),
                roundUp(high[2] - origin[2]));
    }

    // Some models reach a hair over the border of a block, which is too little to count as another block.

    private static int roundDown(float position) {
        return (int) Math.floor(position + 1 / 32f);
    }

    private static int roundUp(float position) {
        return (int) Math.ceil(position - 1 / 32f);
    }

    /** See {@link MeshPacket#flat}. */
    private boolean isFlat(int count) {
        if (low[1] != high[1] || low[1] < origin[1] || low[1] > origin[1] + 16 || count > 256) return false;
        // One bit per block of the 16 x 16. 256 bits take four longs: the upper bits of the index choose the long, and
        // Java only uses the lower 6 bits of a shift distance, so ">>> block" finds the bit in it.
        long[] covered = new long[4];
        for (int quad = 0; quad < count; quad++) {
            float lowX = 16, lowZ = 16, highX = 0, highZ = 0;
            for (int corner : CORNER_STARTS) {
                float x = Float.intBitsToFloat(source[quad * QUAD_INTS + corner]) - origin[0];
                float z = Float.intBitsToFloat(source[quad * QUAD_INTS + corner + 2]) - origin[2];
                lowX = Math.min(lowX, x);
                highX = Math.max(highX, x);
                lowZ = Math.min(lowZ, z);
                highZ = Math.max(highZ, z);
            }
            int blockX = (int) lowX, blockZ = (int) lowZ;
            if (lowX < 0 || lowZ < 0 || blockX > 15 || blockZ > 15) return false;
            if (highX > blockX + 1 || highZ > blockZ + 1) return false;
            int block = blockX | blockZ << 4;
            if ((covered[block >> 6] >>> block & 1) != 0) return false;
            covered[block >> 6] |= 1L << block;
        }
        return true;
    }

    /** Turns a mesh back into BTA's vertices, for tests and the audit. */
    static ByteBuffer decode(MeshPacket packet) {
        var in = packet.data();
        var out = ByteBuffer.allocate(packet.quads * QUAD_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        for (int quad = 0; quad < packet.quads; quad++) {
            int from = quad * PACKED_QUAD_INTS * Integer.BYTES;
            int block = in.getInt(from), templateAt = in.getInt(from + 4) * UNIT_BYTES;
            for (int corner : new int[] {0, 1, 2, 0, 2, 3}) {
                int at = templateAt + corner * QuadTemplates.CORNER_WORDS * Integer.BYTES;
                int normal = in.getInt(at + 16);
                out.putFloat((block & BLOCK_MASK) - BLOCK_BIAS + in.getFloat(at));
                out.putFloat((block >> BLOCK_BITS & BLOCK_MASK) - BLOCK_BIAS + in.getFloat(at + 4));
                out.putFloat((block >> 2 * BLOCK_BITS & BLOCK_MASK) - BLOCK_BIAS + in.getFloat(at + 8));
                out.putInt(in.getInt(at + 12) | normal << 24);
                out.putShort((short) (normal >>> 8));
                out.putInt(in.getInt(at + 20));
                out.putInt(in.getInt(at + 24));
                out.put(in.get(from + 8 + corner)).put(in.get(from + 12 + corner));
            }
        }
        return out.flip();
    }
}
