package dev.kxnar.bta.mesh;

import dev.kxnar.bta.texture.TexelBits;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Turns BTA's vertices into a mesh of a seventh of the size, which terrain_mesh.glsl reads.
 *
 * <p>First come the quads, with four ints each: the block, a template, four shades and four lights. The last two have one
 * byte per corner. Then come the templates. They have eight ints for each of four corners: three floats with the
 * position in the block, the colour, the normal, two floats with the position in the texture, and flags.
 *
 * <p>All values are the bits that BTA would have given to the GPU. The position of a vertex is only split into block and
 * rest if adding them gives exactly the same float again.
 */
final class MeshPacketEncoder {
    /** BTA draws a quad as the triangles 0 1 2 and 0 2 3, so it has six vertices. */
    static final int VERTICES = 6;

    static final int QUAD_BYTES = VERTICES * 28;

    // BTA's vertex in ints. The texture position is spread over three of them.
    private static final int VERTEX = 7, COLOUR = 3, NORMAL = 4, TEXTURE = 5, LIGHT = 6;
    private static final int QUAD = VERTICES * VERTEX;
    /** Where the four corners are among those of a quad. */
    private static final int[] CORNERS = {0, VERTEX, 2 * VERTEX, 5 * VERTEX};

    /** Ints of a quad and bytes of a unit in the result. */
    private static final int QUAD_WORDS = 4, UNIT = 16;
    /** Added to block positions, as some models reach into neighbouring sections. */
    private static final int BLOCK_BIAS = 16;

    private static final int BLOCK_BITS = 10, BLOCK_MASK = (1 << BLOCK_BITS) - 1;

    // Flags of a template. The shader has the same.
    private static final int GLOWS = 1, HAS_MASK = 2;

    /**
     * Within a run, the outermost layer of blocks comes first. One only sees these quads from outside, so they hide the
     * ones behind them. There is one more layer on each side for what reaches out of the section.
     */
    private static final int LAYERS = 18;

    // The quads of the current section.

    private int[] source = new int[QUAD * 1024];
    private int[] quads = new int[QUAD_WORDS * 1024], sorted = new int[QUAD_WORDS * 1024];
    private short[] buckets = new short[1024];
    private final QuadTemplates templates = new QuadTemplates();
    private AtlasTransparency atlas;
    private final float[] origin = new float[3];
    private final float[] low = new float[3], high = new float[3];
    /** How many quads each bucket has, and later where the next one of it goes. */
    private final int[] bucketSizes = new int[MeshPacket.RUNS * LAYERS];

    // The current quad.

    private final float[] positions = new float[12];
    private final int[] template = new int[QuadTemplates.WORDS];

    /**
     * @param vertices as BTA has made them, with positions in a region of 512 blocks
     * @param x,y,z the corner of the section in that region
     * @param sorts whether to group quads by their facing. Translucent ones have to keep their order.
     */
    MeshPacket encode(ByteBuffer vertices, int x, int y, int z, boolean sorts) {
        int count = vertices.remaining() / QUAD_BYTES;
        if (vertices.remaining() % QUAD_BYTES != 0) throw new IllegalArgumentException("not a list of quads");
        makeRoom(count);
        vertices.slice().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(source, 0, count * QUAD);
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
        int size = count * QUAD_WORDS + templates.count * QuadTemplates.WORDS;
        var data = MeshPacketPool.take(size * Integer.BYTES);
        data.asIntBuffer()
                .put(sorted, 0, count * QUAD_WORDS)
                .put(templates.words, 0, templates.count * QuadTemplates.WORDS);
        boolean flat = !sorts && isFlat(count);
        return new MeshPacket(data, size * Integer.BYTES, count, sorts ? starts : null, bounds(), flat);
    }

    private void makeRoom(int count) {
        if (buckets.length >= count) return;
        int size = Math.max(count, buckets.length * 2);
        source = new int[size * QUAD];
        quads = new int[size * QUAD_WORDS];
        sorted = new int[size * QUAD_WORDS];
        buckets = new short[size];
    }

    private void read(int quad, boolean sorts) {
        int from = quad * QUAD;
        if (!isSameVertex(from, from + 3 * VERTEX) || !isSameVertex(from + 2 * VERTEX, from + 4 * VERTEX)) {
            throw new IllegalArgumentException("not a quad");
        }
        int blockX = readPositions(from, 0), blockY = readPositions(from, 1), blockZ = readPositions(from, 2);
        int shades = 0, lights = 0;
        for (int corner = 0; corner < 4; corner++) {
            int vertex = from + CORNERS[corner];
            readCorner(vertex, corner, blockX, blockY, blockZ);
            int light = source[vertex + LIGHT];
            shades |= (light >>> 16 & 255) << corner * Byte.SIZE;
            lights |= (light >>> 24) << corner * Byte.SIZE;
        }
        int number = templates.find(template);
        if (number < 0) number = templates.add(template, sorts ? run() : 0, flags());

        int bucket = sorts ? bucket(templates.run(number)) : 0;
        buckets[quad] = (short) bucket;
        bucketSizes[bucket]++;
        int to = quad * QUAD_WORDS;
        quads[to] = blockX + BLOCK_BIAS | blockY + BLOCK_BIAS << BLOCK_BITS | blockZ + BLOCK_BIAS << 2 * BLOCK_BITS;
        quads[to + 1] = number;
        quads[to + 2] = shades;
        quads[to + 3] = lights;
    }

    private boolean isSameVertex(int a, int b) {
        for (int i = 0; i < VERTEX; i++) if (source[a + i] != source[b + i]) return false;
        return true;
    }

    /**
     * Reads one axis of all corners into {@link #positions}.
     * @return the block that the quad lies in, or 0 if some position cannot be split without changing it
     */
    private int readPositions(int quad, int axis) {
        float least = Float.POSITIVE_INFINITY, most = Float.NEGATIVE_INFINITY;
        for (int corner = 0; corner < 4; corner++) {
            float position = Float.intBitsToFloat(source[quad + CORNERS[corner] + axis]);
            positions[corner * 3 + axis] = position;
            least = Math.min(least, position);
            most = Math.max(most, position);
        }
        low[axis] = Math.min(low[axis], least);
        high[axis] = Math.max(high[axis], most);
        int block = (int) Math.floor(least);
        if (block < -BLOCK_BIAS || block > BLOCK_MASK - BLOCK_BIAS) return 0;
        for (int corner = 0; corner < 4; corner++) {
            float position = positions[corner * 3 + axis];
            if (block + (position - block) != position) return 0;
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
        // BTA has three bytes of colour, three of the normal, and then two floats that begin in the middle of an int.
        template[to + 3] = colour & 0xffffff;
        template[to + 4] = colour >>> 24 | (normal & 0xffff) << 8;
        template[to + 5] = normal >>> 16 | texture << 16;
        template[to + 6] = texture >>> 16 | light << 16;
        template[to + 7] = 0;
    }

    // ---- What the templates look like.

    /** The run that quads with the current template belong to. */
    private int run() {
        boolean mayHaveHoles = atlas == null || isIn(atlas.holes);
        return QuadFacing.RANK[QuadFacing.of(positions)] + (mayHaveHoles ? QuadFacing.COUNT : 0);
    }

    private int flags() {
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

    /** Whether any of these texels is in the part of the texture that the current template shows. */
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

    // ---- Sorting. Quads of the same bucket keep BTA's order.

    /** The bucket of the current quad. They are in the order in which their quads are drawn. */
    private int bucket(int run) {
        int facing = QuadFacing.ORDER[run % QuadFacing.COUNT];
        if (facing == QuadFacing.OTHER) return run * LAYERS;
        int axis = facing >> 1;
        int height = (int) Math.floor(positions[axis] - origin[axis]);
        int layer = Math.max(-1, Math.min(16, height)) + 1;
        boolean highestFirst = (facing & 1) != 0;
        return run * LAYERS + (highestFirst ? LAYERS - 1 - layer : layer);
    }

    /** Turns the sizes of buckets into where they begin. Returns the same for the runs. */
    private int[] findStarts() {
        int[] starts = new int[MeshPacket.RUNS + 1];
        int next = 0;
        for (int bucket = 0; bucket < bucketSizes.length; bucket++) {
            if (bucket % LAYERS == 0) starts[bucket / LAYERS] = next;
            int size = bucketSizes[bucket];
            bucketSizes[bucket] = next;
            next += size;
        }
        starts[MeshPacket.RUNS] = next;
        return starts;
    }

    private void sort(int count) {
        int unitsPerTemplate = QuadTemplates.WORDS * Integer.BYTES / UNIT;
        for (int quad = 0; quad < count; quad++) {
            int from = quad * QUAD_WORDS, to = bucketSizes[buckets[quad]]++ * QUAD_WORDS;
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

    // Some models reach a hair over the border, which nobody could see from another direction.

    private static int roundDown(float position) {
        return (int) Math.floor(position + 1 / 32f);
    }

    private static int roundUp(float position) {
        return (int) Math.ceil(position - 1 / 32f);
    }

    /** See {@link MeshPacket#flat}. */
    private boolean isFlat(int count) {
        if (low[1] != high[1] || low[1] < origin[1] || low[1] > origin[1] + 16 || count > 256) return false;
        // One bit for each of the 16 by 16 blocks that has a quad.
        long[] covered = new long[4];
        for (int quad = 0; quad < count; quad++) {
            float lowX = 16, lowZ = 16, highX = 0, highZ = 0;
            for (int corner : CORNERS) {
                float x = Float.intBitsToFloat(source[quad * QUAD + corner]) - origin[0];
                float z = Float.intBitsToFloat(source[quad * QUAD + corner + 2]) - origin[2];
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

    /** Turns a mesh back into BTA's vertices, to compare them. */
    static ByteBuffer decode(MeshPacket packet) {
        var in = packet.data();
        var out = ByteBuffer.allocate(packet.quads * QUAD_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        for (int quad = 0; quad < packet.quads; quad++) {
            int from = quad * QUAD_WORDS * Integer.BYTES;
            int block = in.getInt(from), templateAt = in.getInt(from + 4) * UNIT;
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
