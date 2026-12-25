package dev.kxnar.bta.mesh;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;

/**
 * Turns finished quads into the words that the terrain shader reads. One per thread.
 *
 * Cube sections hold 8 bytes per quad and one template per face of each block.
 * Everything else holds 16 bytes per quad: block position, template, shade and
 * light. A template is four corners relative to the block with tint, normal and
 * UV, shared by every quad that repeats it. All values are the bits BTA would
 * have uploaded. Positions are only split into block and offset where adding
 * them again returns the same float.
 */
final class MeshPacketEncoder {
    private static final int BIAS = 16, TEMPLATE = 128, TINTS = 32;
    /** Words in BTA's six vertices: position, colour and normal, UV across two halves, shade and light. */
    private static final int QUAD = 42;

    private ByteBuffer words = ByteBuffer.allocateDirect(1 << 18).order(ByteOrder.nativeOrder());
    private int[] quads = new int[4 * 1024];
    private short[] place = new short[1024];
    /** Each quad's words in their final order. */
    private int[] ordered = new int[4 * 1024];

    private int[] source = new int[QUAD * 1024];
    private int[] table = new int[TINTS * 256];
    private byte[] ranks = new byte[256];
    private int[] tflags = new int[256], tGreedy = new int[256];
    private int known;
    private final float[] low = new float[3], high = new float[3];
    /** One per facing for quads without holes, and one for all others. */
    static final int RUNS = 2 * QuadFacing.COUNT;
    /**
     * Quads of one facing are only seen from that side. With the outermost of a
     * section first, those in front come before those they hide.
     */
    private static final int LAYERS = 18;

    private final int[] next = new int[RUNS * LAYERS];
    private final int[] bHead = new int[RUNS * LAYERS], cHead = new int[256], cStamp = new int[256];
    private int[] bNext = new int[1024], cNext = new int[1024], qPlane = new int[1024];
    private boolean[] consumed = new boolean[1024];
    private int cTick;
    private AtlasTransparency atlas;
    private final int[] slots = new int[2048], stamps = new int[2048];
    private int stamp;
    private byte[] faces = new byte[1024];
    private final int[] corners = new int[32];
    private final float[] shape = new float[12];
    private final long[] taken = new long[4];

    private void room(int bytes) {
        if (words.capacity() < bytes)
            words = ByteBuffer.allocateDirect(Math.max(bytes, words.capacity() * 2))
                    .order(ByteOrder.nativeOrder());
        words.clear();
    }

    private void count(int n) {
        if (quads.length >= n * 4) return;
        int size = Math.max(n, quads.length / 2);
        quads = new int[size * 4];
        place = new short[size];
        ordered = new int[size * 4];
        source = new int[size * QUAD];
        bNext = new int[size];
        cNext = new int[size];
        qPlane = new int[size];
        consumed = new boolean[size];
    }

    private MeshPacket finish(int size, int n, int flags, int[] starts, byte[] box, boolean flat) {
        ByteBuffer direct = MeshPacketPool.take(size);
        if (direct != null) {
            direct.put(0, words, 0, size);
            return new MeshPacket(null, direct, size, n, flags, starts, box, false, flat, n);
        }
        byte[] data = new byte[size];
        words.get(0, data);
        return new MeshPacket(data, null, size, n, flags, starts, box, false, flat, n);
    }

    /** Index into {@link #next} for a quad at this height above the section's side in its own direction. */
    private static int place(int run, int height) {
        int facing = QuadFacing.ORDER[run % QuadFacing.COUNT];
        if (facing == QuadFacing.OTHER) return run * LAYERS;
        height = Math.max(-1, Math.min(16, height)) + 1;
        return run * LAYERS + ((facing & 1) == 0 ? height : LAYERS - 1 - height);
    }

    /** 0 for a quad that hides everything behind it. */
    private int behind(float u0, float v0, float u1, float v1) {
        return atlas != null && !atlas.holes.anyIn(u0, v0, u1, v1) ? 0 : QuadFacing.COUNT;
    }

    /** Turns counts per facing in {@link #next} into starts, and leaves next pointing at each run. */
    private int[] runs(int n) {
        int[] starts = new int[RUNS + 1];
        int at = 0;
        for (int i = 0; i < next.length; i++) {
            if (i % LAYERS == 0) starts[i / LAYERS] = at;
            int size = next[i];
            next[i] = at;
            at += size;
        }
        if (at != n) throw new IllegalStateException("incomplete face stream");
        starts[RUNS] = n;
        return starts;
    }

    /** Null if a face is not one side of a unit cube. */
    MeshPacket cubes(CubeQuadBuffer lane) {
        int n = lane.size() / 168;
        PaddedSection section = lane.section();
        PaddedSection.Shape[] shapes = section.shapes();
        atlas = AtlasTransparency.current;
        int header = 16 + (shapes.length - 1) * 6 * 64;
        room(header + n * 8 + 8);
        ByteBuffer out = words;
        out.putInt(section.originX())
                .putInt(section.originY())
                .putInt(section.originZ())
                .putInt(header >> 4);
        if (faces.length < shapes.length * 8) faces = new byte[shapes.length * 8];
        for (int s = 1; s < shapes.length; s++) {
            var shape = shapes[s];
            if (shape == null || shape.faces().size() != 6) return null;
            for (int f = 0; f < 6; f++) {
                var face = shape.faces().get(f);
                int bits = 0;
                float u0 = 2, v0 = 2, u1 = -1, v1 = -1;
                for (int i = 0; i < 4; i++) {
                    var vertex = face.corners().get(i);
                    if ((vertex.x() != 0 && vertex.x() != 1)
                            || (vertex.y() != 0 && vertex.y() != 1)
                            || (vertex.z() != 0 && vertex.z() != 1)) return null;
                    bits |= ((int) vertex.x() | (int) vertex.y() << 1 | (int) vertex.z() << 2) << (3 * i);
                    this.shape[3 * i] = vertex.x();
                    this.shape[3 * i + 1] = vertex.y();
                    this.shape[3 * i + 2] = vertex.z();
                    u0 = Math.min(u0, vertex.u());
                    u1 = Math.max(u1, vertex.u());
                    v0 = Math.min(v0, vertex.v());
                    v1 = Math.max(v1, vertex.v());
                }
                faces[s << 3 | f] = (byte) (QuadFacing.RANK[QuadFacing.of(this.shape)] + behind(u0, v0, u1, v1));
                int cell = tileCell(u0, v0, u1, v1);
                if (cell != 0) bits |= 4096 | (cell >>> 8) << 16;
                int glow = atlas == null || atlas.glow.anyIn(u0, v0, u1, v1) ? 1 << 24 : 0;
                int nf = normalFace(face.nx(), face.ny(), face.nz());
                int normal = (face.nx() & 255) | (face.ny() & 255) << 8 | (face.nz() & 255) << 16 | glow | nf << 25;
                for (int i = 0; i < 4; i++) {
                    var vertex = face.corners().get(i);
                    out.putFloat(vertex.u()).putFloat(vertex.v()).putInt(bits).putInt(normal);
                }
            }
        }
        Arrays.fill(next, 0);
        int[] box = {16, 16, 16, 0, 0, 0};
        lane.each((x, y, z, palette, face, length, shades, lights) -> {
            int run = faces[palette << 3 | face], axis = QuadFacing.ORDER[run % QuadFacing.COUNT] >> 1;
            // The corner of the block will do for either side of it.
            if (axis == 0) for (int i = 0; i < length; i++) next[place(run, x + i)]++;
            else next[place(run, axis == 1 ? y : z)] += length;
            box[0] = Math.min(box[0], x);
            box[1] = Math.min(box[1], y);
            box[2] = Math.min(box[2], z);
            box[3] = Math.max(box[3], x + length);
            box[4] = Math.max(box[4], y + 1);
            box[5] = Math.max(box[5], z + 1);
        });
        int[] starts = runs(n);
        lane.each((x, y, z, palette, face, length, shades, lights) -> {
            int run = faces[palette << 3 | face], axis = QuadFacing.ORDER[run % QuadFacing.COUNT] >> 1;
            int key = x | z << 4 | y << 8 | palette << 12 | face << 20 | shades << 23,
                    spot = place(run, axis == 1 ? y : z);
            for (int i = 0; i < length; i++) {
                int at = header + next[axis == 0 ? place(run, x + i) : spot]++ * 8;
                words.putInt(at, key + i).putInt(at + 4, lights);
            }
        });
        int size = header + n * 8;
        if ((n & 1) != 0) {
            words.putLong(size, 0);
            size += 8;
        }
        var bytes = new byte[6];
        for (int i = 0; i < 6; i++) bytes[i] = (byte) box[i];
        return finish(size, n, 0, starts, bytes, false);
    }

    /**
     * Any quads, as pairs of triangles over corners 0 1 2 and 0 2 3.
     * @param sort group quads by facing. Translucent quads have to keep their order.
     */
    MeshPacket vertices(ByteBuffer in, int originX, int originY, int originZ, boolean sort) {
        int n = in.remaining() / 168;
        if (in.remaining() % 168 != 0 || in.position() != 0) throw new IllegalArgumentException("not a list of quads");
        count(n);
        atlas = AtlasTransparency.current;
        in.slice().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(source, 0, n * QUAD);
        if (++stamp == 0) {
            Arrays.fill(stamps, 0);
            stamp = 1;
        }
        known = 0;
        Arrays.fill(next, 0);
        Arrays.fill(low, Float.POSITIVE_INFINITY);
        Arrays.fill(high, Float.NEGATIVE_INFINITY);
        for (int q = 0; q < n; q++) {
            int p = q * QUAD;
            // Corners 0 1 2, then 0 2 3.
            if (!same(p, p + 21) || !same(p + 14, p + 28)) throw new IllegalArgumentException("not a quad");
            int bx = block(p, 0), by = block(p, 1), bz = block(p, 2), shades = 0, lights = 0;
            for (int k = 0; k < 4; k++) {
                int tail = corner(p + (k == 3 ? 35 : 7 * k), k, bx, by, bz);
                shades |= (tail >>> 16 & 255) << 8 * k;
                lights |= (tail >>> 24) << 8 * k;
            }
            int at = template(sort), run = ranks[at];
            int spot = 0;
            if (sort) {
                int axis = QuadFacing.ORDER[run % QuadFacing.COUNT] >> 1;
                spot = place(
                        run,
                        axis == 3
                                ? 0
                                : (int) Math.floor(
                                        shape[axis] - (axis == 0 ? originX : axis == 1 ? originY : originZ)));
            }
            place[q] = (short) spot;
            next[spot]++;
            quads[4 * q] = bx + BIAS | by + BIAS << 10 | bz + BIAS << 20;
            quads[4 * q + 1] = at;
            quads[4 * q + 2] = shades;
            quads[4 * q + 3] = lights;
        }
        boolean flat = !sort
                && low[1] == high[1]
                && low[1] >= originY
                && low[1] <= originY + 16
                && spread(n, originX, originZ);
        var store = VisibleSections.MAIN.store();
        // The index has 16 bits for each number.
        boolean doGreedy = n > 1 && n < 65536 && (sort || flat) && store != null && store.greedy();
        int outN = doGreedy ? greedyMerge(n, originX, originY, originZ, sort) : n;
        boolean anyMerged = outN < n;
        int[] starts = null;
        if (sort) starts = runs(outN);
        else next[0] = 0;
        for (int q = 0; q < n; q++) {
            if (doGreedy && consumed[q]) continue;
            int word1 = quads[4 * q + 1], tpl = word1 & 0xfffff;
            int dst = next[place[q]]++ * 4;
            ordered[dst] = quads[4 * q];
            ordered[dst + 1] = (outN + tpl * (TEMPLATE >> 4)) | (word1 & 0xfff00000);
            ordered[dst + 2] = quads[4 * q + 2];
            ordered[dst + 3] = quads[4 * q + 3];
        }
        for (int t = 0; t < known; t++) {
            int f = tflags[t], base = t * TINTS;
            table[base + 7] = table[base + 15] = table[base + 23] = table[base + 31] = f;
        }
        int totalBytes = outN * 16 + known * TEMPLATE;
        if (anyMerged) totalBytes += index(outN, totalBytes >> 4) * 16;
        ByteBuffer direct = MeshPacketPool.take(totalBytes);
        byte[] data = null;
        if (direct != null) {
            IntBuffer ib = direct.asIntBuffer();
            ib.put(ordered, 0, outN * 4).put(table, 0, known * TINTS);
            if (anyMerged) ib.put(index, 0, MeshPacket.index(outN) * 4);
        } else {
            data = new byte[totalBytes];
            var ib = ByteBuffer.wrap(data)
                    .order(ByteOrder.nativeOrder())
                    .asIntBuffer()
                    .put(ordered, 0, outN * 4)
                    .put(table, 0, known * TINTS);
            if (anyMerged) ib.put(index, 0, MeshPacket.index(outN) * 4);
        }
        byte[] box = {
            low(low[0] - originX),
            low(low[1] - originY),
            low(low[2] - originZ),
            high(high[0] - originX),
            high(high[1] - originY),
            high(high[2] - originZ)
        };
        for (byte b : box) if (b == Byte.MIN_VALUE) box = null;
        return new MeshPacket(data, direct, totalBytes, outN, MeshPacket.TABLE, starts, box, false, flat, n);
    }

    // BTA's own shader cannot repeat a picture across a quad, so with it every face
    // is drawn for itself. To find the quad that a face is part of, packets with merged
    // quads end in a word with their start, counted back from there, and the number of
    // quads, and then the number of faces before each quad.
    private int[] index = new int[0];

    private int index(int n, int before) {
        int words = MeshPacket.index(n);
        if (index.length < words * 4) index = new int[words * 8];
        Arrays.fill(index, 0, words * 4, 0);
        index[0] = before;
        index[1] = n;
        for (int q = 0, faces = 0; q < n; q++) {
            index[4 + (q >> 1)] |= faces << 16 * (q & 1);
            int w = ordered[4 * q + 1];
            faces += (w >>> 28 & 3) == 0 ? 1 : ((w >>> 20 & 15) + 1) * ((w >>> 24 & 15) + 1);
        }
        return words;
    }

    private static int byteAt(int word, int k) {
        return word >>> (8 * k) & 255;
    }

    private int findMatch(int cell, int tpl, int plane, int sh, int li, int g) {
        if (cStamp[cell] != cTick) return -1;
        for (int q = cHead[cell]; q >= 0; q = cNext[q]) {
            if (!consumed[q]
                    && quads[4 * q + 1] == tpl
                    && qPlane[q] == plane
                    && quads[4 * q + 2] == sh
                    && quads[4 * q + 3] == li) return q;
        }
        return -1;
    }

    /** Exact 2D/1D greedy merging of coplanar, same-template, lighting-compatible unit quads. */
    private int greedyMerge(int n, int originX, int originY, int originZ, boolean sort) {
        // Merge solid opaque runs (0..Facing.COUNT-1) and flat water (!sort). Cutout runs stay unmerged.
        int buckets = sort ? QuadFacing.COUNT * LAYERS : 1;
        Arrays.fill(bHead, 0, buckets, -1);
        Arrays.fill(consumed, 0, n, false);
        for (int q = 0; q < n; q++) {
            int spot = place[q];
            if (spot >= buckets) continue;
            bNext[q] = bHead[spot];
            bHead[spot] = q;
        }
        int outN = n;
        for (int spot = 0; spot < buckets; spot++) {
            int first = bHead[spot];
            if (first < 0 || bNext[first] < 0) continue;
            if (++cTick == 0) {
                Arrays.fill(cStamp, 0);
                cTick = 1;
            }
            int placed = 0;
            for (int q = first; q >= 0; q = bNext[q]) {
                int tpl = quads[4 * q + 1], g = tGreedy[tpl];
                if (g == 0) continue;
                int blk = quads[4 * q],
                        bx = (blk & 1023) - BIAS,
                        by = (blk >> 10 & 1023) - BIAS,
                        bz = (blk >> 20 & 1023) - BIAS;
                int axis = (g & 3) - 1;
                int cu = axis == 0 ? by - originY : bx - originX;
                int cv = axis == 2 ? by - originY : bz - originZ;
                if ((cu | cv) < 0 || cu >= 16 || cv >= 16) continue;
                qPlane[q] = axis == 0 ? bx : axis == 1 ? by : bz;
                int cell = cv << 4 | cu;
                if (cStamp[cell] != cTick) {
                    cStamp[cell] = cTick;
                    cHead[cell] = -1;
                }
                cNext[q] = cHead[cell];
                cHead[cell] = q;
                placed++;
            }
            if (placed < 2) continue;
            for (int cv = 0; cv < 16; cv++)
                for (int cu = 0; cu < 16; cu++) {
                    int cell = cv << 4 | cu;
                    if (cStamp[cell] != cTick) continue;
                    for (int q = cHead[cell]; q >= 0; q = cNext[q]) {
                        if (consumed[q]) continue;
                        int tpl = quads[4 * q + 1], g = tGreedy[tpl];
                        int plane = qPlane[q], sh = quads[4 * q + 2], li = quads[4 * q + 3];
                        int k00 = g >> 4 & 3, k10 = g >> 6 & 3, k01 = g >> 8 & 3, k11 = g >> 10 & 3;
                        boolean flatU = byteAt(sh, k00) == byteAt(sh, k10)
                                && byteAt(sh, k01) == byteAt(sh, k11)
                                && byteAt(li, k00) == byteAt(li, k10)
                                && byteAt(li, k01) == byteAt(li, k11);
                        boolean flatV = byteAt(sh, k00) == byteAt(sh, k01)
                                && byteAt(sh, k10) == byteAt(sh, k11)
                                && byteAt(li, k00) == byteAt(li, k01)
                                && byteAt(li, k10) == byteAt(li, k11);
                        if (!flatU && !flatV) continue;
                        int w = 1;
                        if (flatU) {
                            while (cu + w < 16 && findMatch(cv << 4 | (cu + w), tpl, plane, sh, li, g) >= 0) w++;
                        }
                        int h = 1;
                        if (flatV) {
                            outer:
                            while (cv + h < 16) {
                                for (int x = 0; x < w; x++)
                                    if (findMatch((cv + h) << 4 | (cu + x), tpl, plane, sh, li, g) < 0) break outer;
                                h++;
                            }
                        }
                        if (w == 1 && h == 1) continue;
                        for (int dy = 0; dy < h; dy++)
                            for (int dx = 0; dx < w; dx++) {
                                if (dx == 0 && dy == 0) continue;
                                int m = findMatch((cv + dy) << 4 | (cu + dx), tpl, plane, sh, li, g);
                                consumed[m] = true;
                            }
                        int saved = w * h - 1;
                        outN -= saved;
                        next[spot] -= saved;
                        quads[4 * q + 1] = tpl | (w - 1) << 20 | (h - 1) << 24 | (g & 7) << 28;
                    }
                }
        }
        return outN;
    }

    private boolean same(int a, int b) {
        int[] w = source;
        return w[a] == w[b]
                && w[a + 1] == w[b + 1]
                && w[a + 2] == w[b + 2]
                && w[a + 3] == w[b + 3]
                && w[a + 4] == w[b + 4]
                && w[a + 5] == w[b + 5]
                && w[a + 6] == w[b + 6];
    }

    /** Reads one axis of a quad into {@link #shape}. Returns the block it lies in, or 0 where a float cannot be split. */
    private int block(int p, int axis) {
        int[] w = source;
        float a = Float.intBitsToFloat(w[p + axis]), b = Float.intBitsToFloat(w[p + 7 + axis]);
        float c = Float.intBitsToFloat(w[p + 14 + axis]), d = Float.intBitsToFloat(w[p + 35 + axis]);
        shape[axis] = a;
        shape[3 + axis] = b;
        shape[6 + axis] = c;
        shape[9 + axis] = d;
        float least = Math.min(Math.min(a, b), Math.min(c, d)), most = Math.max(Math.max(a, b), Math.max(c, d));
        if (least < low[axis]) low[axis] = least;
        if (most > high[axis]) high[axis] = most;
        int block = (int) Math.floor(least);
        if (block < -BIAS || block >= 1024 - BIAS) return 0;
        return block + (a - block) == a
                        && block + (b - block) == b
                        && block + (c - block) == c
                        && block + (d - block) == d
                ? block
                : 0;
    }

    /** One corner of the template: colour in three bytes, normal in three bytes, then UV. Returns the word with shade and light. */
    private int corner(int v, int k, int bx, int by, int bz) {
        int[] w = source, c = corners;
        int o = 8 * k, normal = w[v + 4], uv = w[v + 5], tail = w[v + 6];
        c[o] = Float.floatToRawIntBits(shape[3 * k] - bx);
        c[o + 1] = Float.floatToRawIntBits(shape[3 * k + 1] - by);
        c[o + 2] = Float.floatToRawIntBits(shape[3 * k + 2] - bz);
        c[o + 3] = w[v + 3];
        c[o + 4] = normal & 65535;
        c[o + 5] = normal >>> 16 | uv << 16;
        c[o + 6] = uv >>> 16 | tail << 16;
        c[o + 7] = 0;
        return tail;
    }

    /** The number of the template in {@link #corners}. */
    private int template(boolean sort) {
        int[] c = corners;
        int hash = 0;
        // Sums of products, since a chain would wait for each step.
        for (int o = 0; o < 32; o += 8)
            hash = hash * 0x01000193
                    + (c[o] * 0x9e3779b1
                            + c[o + 1] * 0x85ebca77
                            + c[o + 2] * 0xc2b2ae3d
                            + c[o + 3] * 0x27d4eb2f
                            + c[o + 4] * 0x165667b1
                            + c[o + 5] * 0x2545f491
                            + c[o + 6] * 0x6c8e9cf5);
        hash = (hash ^ hash >>> 15) * 0x9e3779b9;
        int slot = hash >>> 21;
        for (int probe = 0; probe < 6; probe++, slot = slot + 1 & 2047) {
            if (stamps[slot] != stamp) {
                stamps[slot] = stamp;
                slots[slot] = known;
                break;
            }
            int k = slots[slot] * TINTS;
            if (Arrays.equals(table, k, k + 32, c, 0, 32)) return slots[slot];
        }
        int at = known++;
        if (ranks.length < known) {
            ranks = Arrays.copyOf(ranks, known * 2);
            tflags = Arrays.copyOf(tflags, known * 2);
            tGreedy = Arrays.copyOf(tGreedy, known * 2);
            table = Arrays.copyOf(table, known * 2 * TINTS);
        }
        // Its facing and precomputed bounds follow from the corners.
        float u0 = Float.POSITIVE_INFINITY,
                v0 = Float.POSITIVE_INFINITY,
                u1 = Float.NEGATIVE_INFINITY,
                v1 = Float.NEGATIVE_INFINITY;
        boolean tinted = false;
        for (int o = 0; o < 32; o += 8) {
            float u = Float.intBitsToFloat(c[o + 5]), v = Float.intBitsToFloat(c[o + 6]);
            if (u < u0) u0 = u;
            if (u > u1) u1 = u;
            if (v < v0) v0 = v;
            if (v > v1) v1 = v;
            if ((c[o + 3] & 0xffffff) != 0xffffff) tinted = true;
        }
        int facing = QuadFacing.of(shape);
        ranks[at] = sort ? (byte) (QuadFacing.RANK[facing] + behind(u0, v0, u1, v1)) : 0;
        int cell = tileCell(u0, v0, u1, v1);
        tGreedy[at] = cell != 0 ? greedyInfo(c, facing, u0, v0, u1, v1, cell) : 0;
        int f = (atlas == null || atlas.glow.anyIn(u0, v0, u1, v1) ? 1 : 0)
                | (tinted && (atlas == null || atlas.mask.anyIn(u0, v0, u1, v1)) ? 2 : 0)
                | (normalFace((byte) (c[3] >> 24), (byte) c[4], (byte) (c[4] >> 8)) << 4)
                | cell;
        tflags[at] = f;
        System.arraycopy(c, 0, table, at * TINTS, 32);
        return at;
    }

    /** Returns 128 | tx<<8 | ty<<16 if UVs lie strictly within one atlas tile cell (tx<64, ty<32), else 0. */
    private int tileCell(float u0, float v0, float u1, float v1) {
        if (atlas == null || atlas.columns <= 0 || atlas.rows <= 0 || !(u1 > u0 && v1 > v0)) return 0;
        int cols = atlas.columns, rows = atlas.rows;
        int tx0 = (int) Math.floor(u0 * cols + 1e-4f), tx1 = (int) Math.floor(u1 * cols - 1e-4f);
        int ty0 = (int) Math.floor(v0 * rows + 1e-4f), ty1 = (int) Math.floor(v1 * rows - 1e-4f);
        if (tx0 == tx1 && ty0 == ty1 && tx0 >= 0 && tx0 < cols && ty0 >= 0 && ty0 < rows && tx0 < 64 && ty0 < 32)
            return 128 | tx0 << 8 | ty0 << 16;
        return 0;
    }

    private static int normalFace(byte nx, byte ny, byte nz) {
        if (ny == 0 && nz == 0) return nx < 0 ? 0 : nx > 0 ? 1 : 7;
        if (nx == 0 && nz == 0) return ny < 0 ? 2 : ny > 0 ? 3 : 7;
        if (nx == 0 && ny == 0) return nz < 0 ? 4 : nz > 0 ? 5 : 7;
        return 7;
    }

    private int greedyInfo(int[] c, int facing, float u0, float v0, float u1, float v1, int cell) {
        if (facing == QuadFacing.OTHER || !(u1 > u0 && v1 > v0)) return 0;
        int tx = cell >>> 8 & 255, ty = cell >>> 16 & 255;
        // Merged quads repeat across a full array layer; require full-tile UVs.
        if (Math.abs(u0 * atlas.columns - tx) > 1e-3f
                || Math.abs(u1 * atlas.columns - (tx + 1)) > 1e-3f
                || Math.abs(v0 * atlas.rows - ty) > 1e-3f
                || Math.abs(v1 * atlas.rows - (ty + 1)) > 1e-3f) return 0;
        int axis = facing >> 1, uAxis = axis == 0 ? 1 : 0, vAxis = axis == 2 ? 1 : 2;
        int k00 = -1, k10 = -1, k01 = -1, k11 = -1;
        int plane = c[axis];
        for (int k = 0; k < 4; k++) {
            int o = 8 * k;
            if (c[o + axis] != plane) return 0;
            float fu = Float.intBitsToFloat(c[o + uAxis]), fv = Float.intBitsToFloat(c[o + vAxis]);
            int cu = fu == 0f ? 0 : fu == 1f ? 1 : -1, cv = fv == 0f ? 0 : fv == 1f ? 1 : -1;
            if ((cu | cv) < 0) return 0;
            int idx = cu | cv << 1;
            if (idx == 0) k00 = k;
            else if (idx == 1) k10 = k;
            else if (idx == 2) k01 = k;
            else k11 = k;
        }
        if ((k00 | k10 | k01 | k11) < 0) return 0;
        int u00 = c[8 * k00 + 5], u10 = c[8 * k10 + 5], u01 = c[8 * k01 + 5], u11 = c[8 * k11 + 5];
        int v00 = c[8 * k00 + 6], v10 = c[8 * k10 + 6], v01 = c[8 * k01 + 6], v11 = c[8 * k11 + 6];
        int uLo = Float.floatToRawIntBits(u0), uHi = Float.floatToRawIntBits(u1);
        int vLo = Float.floatToRawIntBits(v0), vHi = Float.floatToRawIntBits(v1);
        if ((u00 != uLo && u00 != uHi)
                || (u10 != uLo && u10 != uHi)
                || (u01 != uLo && u01 != uHi)
                || (u11 != uLo && u11 != uHi)) return 0;
        if ((v00 != vLo && v00 != vHi)
                || (v10 != vLo && v10 != vHi)
                || (v01 != vLo && v01 != vHi)
                || (v11 != vLo && v11 != vHi)) return 0;
        boolean uW;
        if (u00 == u01 && u10 == u11 && u00 != u10 && v00 == v10 && v01 == v11 && v00 != v01) uW = true;
        else if (u00 == u10 && u01 == u11 && u00 != u01 && v00 == v01 && v10 == v11 && v00 != v10) uW = false;
        else return 0;
        return (axis + 1) | (uW ? 4 : 0) | k00 << 4 | k10 << 6 | k01 << 8 | k11 << 10;
    }

    /** Whether each quad has one of the section's 16 by 16 columns for itself. */
    private boolean spread(int n, int originX, int originZ) {
        if (n > 256) return false;
        Arrays.fill(taken, 0);
        for (int p = 0; p < n * QUAD; p += QUAD) {
            float x0 = 16, z0 = 16, x1 = 0, z1 = 0;
            for (int v = p; v < p + QUAD; v += 7) {
                float x = Float.intBitsToFloat(source[v]) - originX, z = Float.intBitsToFloat(source[v + 2]) - originZ;
                x0 = Math.min(x0, x);
                x1 = Math.max(x1, x);
                z0 = Math.min(z0, z);
                z1 = Math.max(z1, z);
            }
            int x = (int) x0, z = (int) z0, cell = x | z << 4;
            if (x0 < 0
                    || z0 < 0
                    || x > 15
                    || z > 15
                    || x1 > x + 1
                    || z1 > z + 1
                    || (taken[cell >> 6] >>> cell & 1) != 0) return false;
            taken[cell >> 6] |= 1L << cell;
        }
        return true;
    }

    // A hair across the border, as with overlays, is not worth a neighbour's test.
    private static byte low(float v) {
        return clamp((int) Math.floor(v + 1 / 32f));
    }

    private static byte high(float v) {
        return clamp((int) Math.ceil(v - 1 / 32f));
    }

    private static byte clamp(int v) {
        return v < -100 || v > 100 ? Byte.MIN_VALUE : (byte) v;
    }

    /** The vertices a packet draws, for comparison with BTA's own. */
    static void restore(MeshPacket packet, ByteBuffer out) {
        var in = packet.direct != null
                ? packet.direct
                : ByteBuffer.wrap(packet.data).order(ByteOrder.nativeOrder());
        boolean merged = packet.faces > packet.quads;
        int index = merged ? packet.index() * 16 : 0;
        if (merged && (in.getInt(index) * 16 != index || in.getInt(index + 4) != packet.quads))
            throw new AssertionError("index of merged quads");
        for (int face = 0; face < packet.faces; face++) {
            int q = face, part = 0;
            if (merged) {
                // As in MeshPacketShader.
                int low = 0, high = packet.quads, before = 0;
                while (high - low > 1) {
                    int half = low + high >>> 1, first = in.getShort(index + 16 + half * 2) & 0xffff;
                    if (first <= face) {
                        low = half;
                        before = first;
                    } else high = half;
                }
                q = low;
                part = face - before;
            }
            if ((packet.flags & MeshPacket.TABLE) != 0) {
                int block = in.getInt(q * 16), word1 = in.getInt(q * 16 + 4);
                int mAxis = word1 >>> 28 & 3;
                int off = (word1 & 0xfffff) * 16;
                int mw = mAxis == 0 ? 1 : (word1 >>> 20 & 15) + 1, mh = mAxis == 0 ? 1 : (word1 >>> 24 & 15) + 1;
                if (part >= mw * mh) throw new AssertionError("face " + part + " of " + mw + "x" + mh);
                int bx = (block & 1023) - BIAS, by = (block >> 10 & 1023) - BIAS, bz = (block >> 20 & 1023) - BIAS;
                int sh = in.getInt(q * 16 + 8), li = in.getInt(q * 16 + 12);
                int du = part % mw, dv = part / mw;
                int dx = mAxis == 1 ? 0 : du, dy = mAxis == 1 ? du : mAxis == 3 ? dv : 0, dz = mAxis == 3 ? 0 : dv;
                for (int i = 0; i < 6; i++) {
                    int k = i < 3 ? i : i == 3 ? 0 : i - 2;
                    int at = off + k * 32;
                    out.putFloat(bx + dx + in.getFloat(at))
                            .putFloat(by + dy + in.getFloat(at + 4))
                            .putFloat(bz + dz + in.getFloat(at + 8))
                            .putInt(in.getInt(at + 12))
                            .putShort((short) in.getInt(at + 16))
                            .putInt(in.getInt(at + 20))
                            .putInt(in.getInt(at + 24))
                            .put((byte) (sh >>> 8 * k))
                            .put((byte) (li >>> 8 * k));
                }
            } else
                for (int i = 0; i < 6; i++) {
                    int k = i < 3 ? i : i == 3 ? 0 : i - 2;
                    int at = in.getInt(12) * 16 + q * 8, key = in.getInt(at);
                    int side = 16 + ((key >> 12 & 255) - 1) * 384 + (key >> 20 & 7) * 64 + k * 16;
                    int corner = in.getInt(side + 8) >>> 3 * k, normal = in.getInt(side + 12) & 0xffffff;
                    out.putFloat(in.getInt(0) + (key & 15) + (corner & 1))
                            .putFloat(in.getInt(4) + (key >> 8 & 15) + (corner >> 1 & 1))
                            .putFloat(in.getInt(8) + (key >> 4 & 15) + (corner >> 2 & 1))
                            .putInt(0xffffff | normal << 24)
                            .putShort((short) (normal >>> 8))
                            .putInt(in.getInt(side))
                            .putInt(in.getInt(side + 4))
                            .put((byte) ((1 + (key >>> 23 + 2 * k & 3)) * 255 / 4))
                            .put((byte) (in.getInt(at + 4) >>> 8 * k));
                }
        }
    }
}
