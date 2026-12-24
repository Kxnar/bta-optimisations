package dev.kxnar.bta.mesh;

import dev.kxnar.bta.world.BlockCells;
import java.nio.BufferOverflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.util.helper.LightIndexHelper;

/** Immutable, one-cell padded volume. No world, renderer, registry, GL or mutable model handles. */
public final class PaddedSection {
    public static final int Z = 18, Y = Z * Z, SIZE = Y * 18;

    public record Vertex(float x, float y, float z, float u, float v) {}

    public record Face(int step, int up, int left, byte nx, byte ny, byte nz, List<Vertex> corners) {
        public Face {
            corners = List.copyOf(corners);
        }
    }

    public record Shape(boolean ambient, List<Face> faces) {
        public Shape {
            faces = List.copyOf(faces);
        }
    }

    interface Run {
        void faces(int x, int y, int z, int palette, int face, int length, int shades, int lights);
    }

    int originX() {
        return originX;
    }

    int originY() {
        return originY;
    }

    int originZ() {
        return originZ;
    }

    Shape[] shapes() {
        return shapes;
    }

    private final int originX, originY, originZ;
    private final boolean ambient;
    private final byte[] cells, levels;
    private final short[] centerRaw;
    private final byte[] centerLights, centerPalette;
    private final Shape[] shapes;
    private final int[] filled;
    private boolean filledReady;

    public PaddedSection(int x, int y, int z, boolean ao, byte[] cells, byte[] levels, Shape[] shapes) {
        this(x, y, z, ao, cells.clone(), levels.clone(), null, null, null, shapes.clone(), new int[Z * Z]);
        prepareFilled();
    }

    PaddedSection(
            int x,
            int y,
            int z,
            boolean ao,
            byte[] cells,
            byte[] levels,
            short[] centerRaw,
            byte[] centerLights,
            byte[] centerPalette,
            Shape[] shapes,
            int[] filled) {
        if (cells.length != SIZE || levels.length != SIZE) throw new IllegalArgumentException();
        this.cells = cells;
        this.levels = levels;
        this.centerRaw = centerRaw;
        this.centerLights = centerLights;
        this.centerPalette = centerPalette;
        this.shapes = shapes;
        this.filled = filled;
        originX = x & 511;
        originY = y;
        originZ = z & 511;
        ambient = ao;
    }

    void prepareFilled() {
        if (filledReady) return;
        if (centerRaw != null) {
            short[] raw = centerRaw;
            byte[] cl = centerLights, pal = centerPalette, c = cells, lv = levels;
            for (int ly = 0; ly < 16; ly++) {
                int ySrc = ly << 8;
                int yDest = (ly + 1) * Y + 1;
                for (int lz = 0; lz < 16; lz++) {
                    int src = ySrc | (lz << 4);
                    int dest = yDest + (lz + 1) * Z;
                    System.arraycopy(cl, src, lv, dest, 16);
                    for (int lx = 0; lx < 16; lx++) {
                        int id = raw[src + lx] & BlockCells.ID_MASK;
                        c[dest + lx] = id == 0 ? 0 : pal[id];
                    }
                }
            }
        }
        for (int row = 0; row < filled.length; row++) {
            int mask = 0;
            int base = row * Z;
            for (int i = 0; i < Z; i++) if (this.cells[base + i] != 0) mask |= 1 << i;
            filled[row] = mask;
        }
        filledReady = true;
    }

    private int surface(int row) {
        int here = filled[row];
        int buried = (here >>> 1) & (here << 1) & filled[row - Z] & filled[row + Z] & filled[row - 1] & filled[row + 1];
        return here & ~buried & 0x1fffe;
    }

    private boolean solid(int p) {
        return cells[p] != 0;
    }

    // The input contract restricts these faces to unrotated, opaque unit cubes next to
    // air. Each ambient contribution is exactly zero or one. BTA averages packed
    // light pairwise, so swapping the two side arguments can change rounding.
    private boolean face(
            ByteBuffer out, Packed packed, Face face, boolean ao, int q, int x, int y, int z, int palette, int index) {
        int lights = 0, shades = 0;
        for (int k = 0; k < 4; k++) {
            int shade = 255;
            byte light = levels[q];
            if (ao) {
                int side = k < 2 ? face.left : -face.left;
                int vertical = k == 0 || k == 3 ? face.up : -face.up;
                boolean a = solid(q + side), b = solid(q + vertical);
                boolean diagonal = (a && b) || solid(q + side + vertical);
                shade = (4 - (a ? 1 : 0) - (b ? 1 : 0) - (diagonal ? 1 : 0)) * 255 / 4;
                light = LightIndexHelper.avg(
                        light,
                        a ? light : levels[q + side],
                        b ? light : levels[q + vertical],
                        diagonal ? light : levels[q + side + vertical]);
            }
            if (packed != null) {
                shades |= (shade >>> 6) << (2 * k);
                lights |= (light & 255) << (8 * k);
                continue;
            }
            Vertex vertex = face.corners.get(k);
            out.putFloat(originX + x + vertex.x)
                    .putFloat(originY + y + vertex.y)
                    .putFloat(originZ + z + vertex.z);
            out.put((byte) -1)
                    .put((byte) -1)
                    .put((byte) -1)
                    .put(face.nx)
                    .put(face.ny)
                    .put(face.nz);
            out.putFloat(vertex.u).putFloat(vertex.v).put((byte) shade).put(light);
            if (k == 2) {
                // The terrain VBO is two triangles per face, in the original vertex order.
                int end = out.position();
                out.put(end, out, end - 84, 28);
                out.put(end + 28, out, end - 28, 28);
                out.position(end + 56);
            }
        }
        return packed == null || packed.add(x, y, z, palette, index, shades, lights);
    }

    public static final class Output {
        private ByteBuffer buffer = ByteBuffer.allocate(32768).order(ByteOrder.nativeOrder());

        private ByteBuffer reserve() {
            if (buffer.remaining() < 168) {
                if (buffer.capacity() >= 2097152) return null;
                var more = ByteBuffer.allocate(buffer.capacity() * 2).order(buffer.order());
                more.put(buffer.flip());
                buffer = more;
            }
            return buffer;
        }

        public ByteBuffer view() {
            return buffer.asReadOnlyBuffer().flip();
        }

        public int size() {
            return buffer.position();
        }
    }

    /** Each packed record has one local origin, palette and face index, four two-bit
     * shade codes and four unmodified light bytes. Only flat, consecutive X faces
     * with identical lighting may share storage. Expansion preserves both triangles
     * and repeats the original UVs on every block, including at atlas boundaries. */
    public static final class Packed {
        private static final long RUN = 1L << 31, LENGTH = 15L << 40;
        private long[] faces = new long[256];
        private int count, quads;
        private PaddedSection section;

        private void reset(PaddedSection source) {
            count = quads = 0;
            section = source;
        }

        private boolean add(int x, int y, int z, int palette, int index, int shade, int light) {
            if (index > 7 || quads >= 2097152 / 168) return false;
            ++quads;
            long face = x | z << 4 | y << 8 | palette << 12 | index << 20 | shade << 23;
            if (shade == (shade & 3) * 85 && light == (light & 255) * 0x01010101) {
                face |= RUN | (light & 255L) << 32;
                if (x > 0 && count != 0) {
                    long prev = faces[count - 1];
                    long length = (prev & LENGTH) >>> 40;
                    if ((prev & RUN) != 0 && length < 15 && (prev & ~LENGTH) + length + 1 == face) {
                        faces[count - 1] = prev + (1L << 40);
                        return true;
                    }
                }
            } else face |= (long) light << 32;
            if (count == faces.length) faces = Arrays.copyOf(faces, count * 2);
            faces[count++] = face;
            return true;
        }

        public int size() {
            return quads * 168;
        }

        public int storage() {
            return count * Long.BYTES;
        }

        /** Faces along X with equal lighting count as one run. */
        void each(Run visitor) {
            for (int i = 0; i < count; i++) {
                long word = faces[i];
                int length = 1, lights = (int) (word >>> 32);
                if ((word & RUN) != 0) {
                    length += (int) ((word & LENGTH) >>> 40);
                    lights = (lights & 255) * 0x01010101;
                }
                visitor.faces(
                        (int) word & 15,
                        (int) (word >> 8 & 15),
                        (int) (word >> 4 & 15),
                        (int) (word >> 12 & 255),
                        (int) (word >> 20 & 7),
                        length,
                        (int) (word >> 23 & 255),
                        lights);
            }
        }

        // The six terrain vertices are [0,1,2,0,2,3]. Use the same four
        // native words for repeated corners instead of copying from the VBO.
        private static void vertex(ByteBuffer dst, int offset, long xy, long zn, long uv, int tail) {
            dst.putLong(offset, xy);
            dst.putLong(offset + 8, zn);
            dst.putLong(offset + 16, uv);
            dst.putInt(offset + 24, tail);
        }

        private static void expand(ByteBuffer dst, Face face, int x, int y, int z, int shades, int lights) {
            int base = dst.position();
            long tint = 0xffffffL << 32 | (long) face.nx << 56;
            int normals = (face.ny & 255) | (face.nz & 255) << 8;
            for (int k = 0; k < 4; k++) {
                Vertex v = face.corners.get(k);
                int shade = (1 + (shades >>> (2 * k) & 3)) * 255 / 4;
                // 3 floats, white RGB, normal XYZ, 2 floats, shade and light.
                long xy = (Float.floatToRawIntBits(x + v.x) & 0xffffffffL)
                        | (long) Float.floatToRawIntBits(y + v.y) << 32;
                long zn = (Float.floatToRawIntBits(z + v.z) & 0xffffffffL) | tint;
                int rawV = Float.floatToRawIntBits(v.v);
                long uv = normals | (Float.floatToRawIntBits(v.u) & 0xffffffffL) << 16 | (long) rawV << 48;
                int tail = (rawV >>> 16) | shade << 16 | (lights >>> (8 * k)) << 24;
                vertex(dst, base + (k == 3 ? 140 : k * 28), xy, zn, uv, tail);
                if (k == 0) vertex(dst, base + 84, xy, zn, uv, tail);
                if (k == 2) vertex(dst, base + 112, xy, zn, uv, tail);
            }
            dst.position(base + 168);
        }

        public void write(ByteBuffer target) {
            if (target.remaining() < size()) throw new BufferOverflowException();
            ByteOrder order = target.order();
            target.order(ByteOrder.nativeOrder());
            try {
                for (int i = 0; i < count; i++) {
                    long word = faces[i];
                    int x = section.originX + (int) (word & 15);
                    int z = section.originZ + (int) (word >> 4 & 15);
                    int y = section.originY + (int) (word >> 8 & 15);
                    Face face = section.shapes[(int) (word >> 12 & 255)].faces.get((int) (word >> 20 & 7));
                    int shades = (int) (word >> 23 & 255);
                    int lights = (int) (word >>> 32);
                    int end = x;
                    if ((word & RUN) != 0) {
                        end += (int) ((word & LENGTH) >>> 40);
                        lights = (lights & 255) * 0x01010101;
                    }
                    for (; x <= end; x++) {
                        if (ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN) {
                            expand(target, face, x, y, z, shades, lights);
                            continue;
                        }
                        for (int k = 0; k < 4; k++) {
                            Vertex vertex = face.corners.get(k);
                            int shade = (1 + (shades >>> (2 * k) & 3)) * 255 / 4;
                            target.putFloat(x + vertex.x).putFloat(y + vertex.y).putFloat(z + vertex.z);
                            target.put((byte) -1)
                                    .put((byte) -1)
                                    .put((byte) -1)
                                    .put(face.nx)
                                    .put(face.ny)
                                    .put(face.nz);
                            target.putFloat(vertex.u)
                                    .putFloat(vertex.v)
                                    .put((byte) shade)
                                    .put((byte) (lights >>> (8 * k)));
                            if (k == 2) {
                                int last = target.position();
                                target.put(last, target, last - 84, 28);
                                target.put(last + 28, target, last - 28, 28);
                                target.position(last + 56);
                            }
                        }
                    }
                }
            } finally {
                target.order(order);
            }
        }
    }

    public boolean pack(int first, int end, Packed packed) {
        packed.reset(this);
        return walk(first, end, null, packed);
    }

    public boolean mesh(int first, int end, Output out) {
        out.buffer.clear();
        return walk(first, end, out, null);
    }

    private boolean walk(int first, int end, Output out, Packed packed) {
        prepareFilled();
        for (int y = first; y < end; y++)
            for (int z = 0; z < 16; z++) {
                int row = (y + 1) * Z + z + 1;
                int visible = surface(row);
                while (visible != 0) {
                    int bit = Integer.numberOfTrailingZeros(visible);
                    visible &= visible - 1;
                    int p = row * Z + bit;
                    int palette = Byte.toUnsignedInt(cells[p]);
                    Shape shape = shapes[palette];
                    for (int index = 0; index < shape.faces.size(); index++) {
                        Face f = shape.faces.get(index);
                        if (solid(p + f.step)) continue;
                        ByteBuffer target = packed == null ? out.reserve() : null;
                        if (packed == null && target == null) return false;
                        if (!face(
                                target, packed, f, ambient && shape.ambient, p + f.step, bit - 1, y, z, palette, index))
                            return false;
                    }
                }
            }
        return true;
    }
}
