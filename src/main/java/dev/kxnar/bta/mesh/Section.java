package dev.kxnar.bta.mesh;

import java.nio.*;
import java.util.List;
import net.minecraft.core.util.helper.LightIndexHelper;

/** Immutable, one-cell padded volume. No world, renderer, registry, GL or mutable model handles. */
public final class Section {
    public static final int Z = 18, Y = Z * Z, SIZE = Y * 18;
    public record Vertex(float x, float y, float z, float u, float v) {}
    public record Face(int step, int up, int left, byte nx, byte ny, byte nz, List<Vertex> corners) {
        public Face { corners = List.copyOf(corners); }
    }
    public record Shape(boolean ambient, List<Face> faces) {
        public Shape { faces = List.copyOf(faces); }
    }

    private final int originX, originY, originZ;
    private final boolean ambient;
    private final byte[] cells, levels;
    private final Shape[] shapes;
    private final int[] filled = new int[Z * Z];

    public Section(int x, int y, int z, boolean ao, byte[] cells, byte[] levels, Shape[] shapes) {
        if (cells.length != SIZE || levels.length != SIZE) throw new IllegalArgumentException();
        this.cells = cells.clone();
        this.levels = levels.clone();
        this.shapes = shapes.clone();
        originX = x & 511;
        originY = y;
        originZ = z & 511;
        ambient = ao;
        for (int row = 0; row < filled.length; row++) {
            int mask = 0;
            for (int i = 0; i < Z; i++) if (this.cells[row * Z + i] != 0) mask |= 1 << i;
            filled[row] = mask;
        }
    }

    private boolean solid(int p) { return cells[p] != 0; }

    // The input contract restricts these faces to unrotated, opaque unit cubes next to
    // air. Each ambient contribution is exactly zero or one. BTA averages packed
    // light pairwise, so swapping the two side arguments can change rounding.
    private void face(ByteBuffer out, Face f, boolean ao, int q, int x, int y, int z) {
        for (int k = 0; k < 4; k++) {
            int shade = 255;
            byte light = levels[q];
            if (ao) {
                int side = k < 2 ? f.left : -f.left;
                int vertical = k == 0 || k == 3 ? f.up : -f.up;
                boolean a = solid(q + side), b = solid(q + vertical);
                boolean diagonal = (a && b) || solid(q + side + vertical);
                shade = (4 - (a ? 1 : 0) - (b ? 1 : 0) - (diagonal ? 1 : 0)) * 255 / 4;
                light = LightIndexHelper.avg(light, a ? light : levels[q + side],
                        b ? light : levels[q + vertical], diagonal ? light : levels[q + side + vertical]);
            }
            Vertex v = f.corners.get(k);
            out.putFloat(x + v.x).putFloat(y + v.y).putFloat(z + v.z);
            out.put((byte)-1).put((byte)-1).put((byte)-1).put(f.nx).put(f.ny).put(f.nz);
            out.putFloat(v.u).putFloat(v.v).put((byte)shade).put(light);
            if (k == 2) {
                // The terrain VBO is two triangles per face, in the original vertex order.
                int end = out.position();
                out.put(end, out, end - 84, 28);
                out.put(end + 28, out, end - 28, 28);
                out.position(end + 56);
            }
        }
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

        public ByteBuffer view() { return buffer.asReadOnlyBuffer().flip(); }
        public int size() { return buffer.position(); }
    }

    public boolean mesh(int first, int end, Output out) {
        out.buffer.clear();
        for (int y = first; y < end; y++) for (int z = 0; z < 16; z++) {
            int row = (y + 1) * Z + z + 1;
            int here = filled[row];
            int buried = (here >>> 1) & (here << 1) & filled[row - Z] & filled[row + Z]
                    & filled[row - 1] & filled[row + 1];
            int visible = here & ~buried & 0x1fffe;
            while (visible != 0) {
                int bit = Integer.numberOfTrailingZeros(visible);
                visible &= visible - 1;
                int p = row * Z + bit;
                Shape shape = shapes[Byte.toUnsignedInt(cells[p])];
                for (int index = 0; index < shape.faces.size(); index++) {
                    Face f = shape.faces.get(index);
                    if (solid(p + f.step)) continue;
                    ByteBuffer target = out.reserve();
                    if (target == null) return false;
                    face(target, f, ambient && shape.ambient, p + f.step,
                            originX + bit - 1, originY + y, originZ + z);
                }
            }
        }
        return true;
    }
}
