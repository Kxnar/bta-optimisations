package dev.kxnar.bta.mesh;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/** The packed search against one that asks every question the plain way. */
public final class TerrainViewTests {
    private static final int XS = 13, ZS = 13;

    private record Section(int x, int y, int z, long openings, boolean solid, boolean water, boolean loose) {}

    public static void run() {
        var random = new Random(0x7e44);
        for (int i = 0; i < 2_000_000; i++) {
            int low = random.nextInt() & 0x1f1f1f1f, high = random.nextInt() & 0x1f1f;
            // Half of them exactly on a limit.
            float x = random.nextInt(80) - 40, y = random.nextInt(80) - 40, z = random.nextInt(80) - 40;
            if (i % 2 == 0) {
                x += random.nextFloat();
                y += random.nextFloat();
                z += random.nextFloat();
            }
            assert QuadFacing.visible(x, y, z, low, high)
                    == QuadFacing.visible(
                            x,
                            y,
                            z,
                            (byte) low,
                            (byte) (low >> 8),
                            (byte) (low >> 16),
                            (byte) (low >> 24),
                            (byte) high,
                            (byte) (high >> 8));
        }
        long shown = 0, extra = 0;
        for (int world = 0; world < 60; world++) {
            int ys = world % 3 == 0 ? 16 : 8,
                    firstX = random.nextInt(4000) - 2000,
                    firstZ = random.nextInt(4000) - 2000;
            var view = new VisibleSections();
            assert view.all;
            view.all = false;
            view.store(new MeshPacket.Store() {
                int at;

                @Override
                public int put(MeshPacket packet) {
                    return at++;
                }

                @Override
                public void free(int at, int words) {}
            });
            view.resize(XS, ys, ZS);
            view.place(firstX, firstZ);
            var sections = new HashMap<Integer, Section>();
            fill(view, sections, random, firstX, firstZ, ys, 1);
            for (int look = 0; look < 40; look++) {
                if (look % 10 == 5) {
                    // The grid follows the player, and columns that left it are cleared.
                    int nextX = firstX + random.nextInt(3) - 1, nextZ = firstZ + random.nextInt(3) - 1;
                    for (int x = 0; x < XS; x++)
                        for (int z = 0; z < ZS; z++) {
                            int wx = firstX + x, wz = firstZ + z;
                            if (wx >= nextX && wx < nextX + XS && wz >= nextZ && wz < nextZ + ZS) continue;
                            for (int y = 0; y < ys; y++) {
                                view.clear(slot(wx, y, wz, ys));
                                sections.remove(slot(wx, y, wz, ys));
                            }
                        }
                    firstX = nextX;
                    firstZ = nextZ;
                    view.place(firstX, firstZ);
                    fill(view, sections, random, firstX, firstZ, ys, 0.1f);
                }
                double x = (firstX + random.nextDouble() * XS) * 16, z = (firstZ + random.nextDouble() * ZS) * 16;
                double y = random.nextInt(8) == 0 ? random.nextDouble() * 600 - 200 : random.nextDouble() * ys * 16;
                var projection = new Matrix4f()
                        .perspective((float) Math.toRadians(30 + random.nextInt(80)), 1.7f, 0.05f, XS * 16);
                // Some look exactly along an axis or straight up and down.
                float pitch = random.nextInt(4) == 0 ? random.nextInt(3) * 90 - 90 : random.nextFloat() * 180 - 90;
                float yaw = random.nextInt(4) == 0 ? random.nextInt(4) * 90 : random.nextFloat() * 360;
                var turn = new Matrix4f().rotateX((float) Math.toRadians(pitch)).rotateY((float) Math.toRadians(yaw));
                boolean sealed = random.nextInt(8) == 0;
                view.update(projection, turn, x, y, z, sealed);
                var must = search(sections, new Matrix4f(projection).mul(turn), x, y, z, sealed, firstX, firstZ, ys, 0);
                var may =
                        search(sections, new Matrix4f(projection).mul(turn), x, y, z, sealed, firstX, firstZ, ys, 0.1f);
                var got = new HashSet<Integer>();
                int far = 0, before = 0, solids = 0, waters = 0;
                Section last = null;
                boolean strays = false;
                for (int i = 0; i < view.count; i++) {
                    int slot = view.visible[i];
                    var s = sections.get(slot);
                    assert s != null && got.add(slot);
                    if (!may.contains(slot)) {
                        assert s.loose : "drawn without need";
                        strays = true;
                    } else if (!strays) {
                        // Every line of sight goes through columns further and further away, and only up or only down
                        // in each.
                        int column =
                                Math.abs(s.x - (int) Math.floor(x / 16)) + Math.abs(s.z - (int) Math.floor(z / 16));
                        int layer = s.y - Math.max(-1, Math.min(ys, (int) Math.floor(y / 16)));
                        if (!s.loose) {
                            assert column >= far : "not nearest first";
                            if (last != null && last.x == s.x && last.z == s.z)
                                assert layer > before && before >= 0 || layer < before && layer < 0
                                        : "not nearest first";
                            far = column;
                            before = layer;
                            last = s;
                        }
                    }
                    if (s.solid) assert view.visibleSolid[solids++] == slot;
                    if (s.water) assert view.visibleWater[waters++] == slot;
                    assert view.sees(s.x * 16 + 1, s.y * 16 + 1, s.z * 16 + 1, s.x * 16 + 2, s.y * 16 + 2, s.z * 16 + 2)
                            || s.loose;
                }
                assert solids == view.solidCount && waters == view.waterCount;
                assert got.containsAll(must) : "missing sections";
                view.all = true;
                view.update(new Matrix4f(projection), new Matrix4f(turn), x, y, z, sealed);
                var every = new HashSet<Integer>();
                for (int i = 0; i < view.count; i++) assert every.add(view.visible[i]);
                assert every.containsAll(got) : "fewer sections without walls";
                for (var s : sections.entrySet())
                    if (!every.contains(s.getKey())) {
                        var c = s.getValue();
                        if (!c.solid && !c.water) continue;
                        assert !seen(new Matrix4f(projection).mul(turn), c.x * 16 - x, c.y * 16 - y, c.z * 16 - z)
                                : "left out in view";
                    }
                view.all = false;
                int stored = 0;
                for (int at : view.address) if (at >= 0) stored++;
                assert stored == view.stored() : stored + " sections, and not " + view.stored();
                shown += must.size();
                extra += got.size() - must.size();
            }
        }
        assert shown > 100_000 : shown;
        System.out.println("2,400 searches of " + shown + " visible sections passed, " + extra
                + " more for slack and geometry outside of its cube");
    }

    /** Whether some point of a section is in the picture. */
    private static boolean seen(Matrix4f clip, double x, double y, double z) {
        for (int i = 0; i < 125; i++) {
            var p = clip.transform(
                    new Vector4f((float) x + i % 5 * 4, (float) y + i / 5 % 5 * 4, (float) z + i / 25 * 4, 1));
            if (Math.abs(p.x) < p.w && Math.abs(p.y) < p.w && Math.abs(p.z) < p.w) return true;
        }
        return false;
    }

    private static int slot(int x, int y, int z, int ys) {
        return (Math.floorMod(z, ZS) * ys + y) * XS + Math.floorMod(x, XS);
    }

    private static void fill(
            VisibleSections view,
            Map<Integer, Section> sections,
            Random random,
            int firstX,
            int firstZ,
            int ys,
            float part) {
        for (int x = firstX; x < firstX + XS; x++)
            for (int z = firstZ; z < firstZ + ZS; z++)
                for (int y = 0; y < ys; y++) {
                    if (random.nextFloat() > part) continue;
                    int slot = slot(x, y, z, ys);
                    long openings = switch (random.nextInt(4)) {
                        case 0, 1 -> SectionOpenings.ALL;
                        case 2 -> random.nextLong() & SectionOpenings.ALL;
                        default -> random.nextLong() & random.nextLong() & SectionOpenings.ALL;
                    };
                    boolean loose = random.nextInt(40) == 0;
                    MeshPacket solid = random.nextInt(3) == 0 ? null : packet(random, loose),
                            water = random.nextInt(6) == 0 ? packet(random, false) : null;
                    view.show(slot, x * 16, y * 16, z * 16, new SectionMesh(solid, water, null, openings));
                    if (solid != null) row(view, slot, x * 16, y * 16, z * 16, solid);
                    sections.put(
                            slot, new Section(x, y, z, openings, solid != null, water != null, loose && solid != null));
                }
    }

    private static MeshPacket packet(Random random, boolean loose) {
        int[] starts = null;
        int quads = 1 + random.nextInt(500);
        if (random.nextInt(3) != 0) {
            starts = new int[2 * QuadFacing.COUNT + 1];
            int limit = random.nextInt(50) == 0 ? 70_000 : random.nextInt(3) * 200, holes = random.nextInt(2);
            for (int i = 0; i < 2 * QuadFacing.COUNT; i++)
                starts[i + 1] = starts[i] + (i < QuadFacing.COUNT || holes == 1 ? random.nextInt(limit + 1) : 0);
            quads = starts[2 * QuadFacing.COUNT];
        }
        byte[] box = loose
                ? new byte[] {-2, 0, 0, 16, 16, 16}
                : new byte[] {(byte) random.nextInt(8), 0, 1, (byte) (9 + random.nextInt(8)), 16, 16};
        return new MeshPacket(null, 16, quads, random.nextBoolean() ? MeshPacket.TABLE : 0, starts, box, false, false);
    }

    /** What is packed into a row has to give the packet back. */
    private static void row(VisibleSections view, int slot, int x, int y, int z, MeshPacket packet) {
        int[] rows = view.rows;
        int o = VisibleSections.FIRST + slot * VisibleSections.ROW,
                kind = rows[o + VisibleSections.BOX + 1] >>> VisibleSections.KIND & 3;
        assert rows[o] == x && rows[o + 1] == y && rows[o + 2] == z;
        assert rows[o + VisibleSections.AT] == (view.address[slot * 2] | packet.flags)
                && rows[o + VisibleSections.QUADS] == packet.quads;
        assert rows[o + VisibleSections.BOX + 1] < 0;
        for (int i = 0; i < 6; i++)
            assert (byte) (rows[o + VisibleSections.BOX + (i >> 2)] >>> (i & 3) * 8) == packet.box[i];
        if (packet.starts == null) {
            assert kind == VisibleSections.WHOLE;
            return;
        }
        boolean wide = packet.quads > 65535, holes = false;
        int empty = 0;
        for (int i = 0; i < 2 * QuadFacing.COUNT; i++) {
            int count = packet.starts[i + 1] - packet.starts[i];
            holes |= i >= QuadFacing.COUNT && count != 0;
            if (count == 0) empty |= 1 << i;
            if (packet.quads < 65536)
                assert (rows[o + VisibleSections.RUNS + (i >> 1)] >>> (i & 1) * 16 & 0xffff) == packet.starts[i];
        }
        if (!wide) assert rows[o + VisibleSections.EMPTY] == (packet.quads | empty << 16);
        assert kind == (wide ? VisibleSections.LONG : holes ? VisibleSections.BOTH : VisibleSections.FULL);
    }

    /** Slots with geometry that light can reach the eye from. Planes are moved outwards by this many blocks. */
    private static Set<Integer> search(
            Map<Integer, Section> sections,
            Matrix4f clip,
            double ex,
            double ey,
            double ez,
            boolean sealed,
            int firstX,
            int firstZ,
            int ys,
            float slack) {
        float[][] planes = new float[6][4];
        for (int i = 0; i < 6; i++)
            for (int c = 0; c < 4; c++) planes[i][c] = clip.get(c, 3) + (i % 2 == 0 ? 1 : -1) * clip.get(c, i / 2);
        int cx = (int) Math.floor(ex / 16),
                cy = Math.max(-1, Math.min(ys, (int) Math.floor(ey / 16))),
                cz = (int) Math.floor(ez / 16);
        boolean walls = !sealed && cy >= 0 && cy < ys;
        // By distance from the eye's section, so that all ways in are known when a section's turn comes.
        var ways = new HashMap<List<Integer>, Integer>();
        var order = new ArrayDeque<List<Integer>>();
        order.add(List.of(cx, cy, cz));
        ways.put(List.of(cx, cy, cz), 63);
        var result = new HashSet<Integer>();
        for (boolean first = true; !order.isEmpty(); first = false) {
            var at = order.poll();
            int x = at.get(0), y = at.get(1), z = at.get(2);
            var s = y < 0 || y >= ys ? null : sections.get(slot(x, y, z, ys));
            if (s != null && (s.solid || s.water)) result.add(slot(x, y, z, ys));
            for (int out = 0; out < 6; out++) {
                boolean open = first || !walls || s == null;
                for (int in = 0; in < 6 && !open; in++)
                    open = (ways.get(at) >> in & 1) != 0 && (s.openings >>> in * 6 + out & 1) != 0;
                int step = out % 2 == 0 ? -1 : 1,
                        nx = x + (out / 2 == 0 ? step : 0),
                        ny = y + (out / 2 == 1 ? step : 0),
                        nz = z + (out / 2 == 2 ? step : 0);
                int from = out / 2 == 0 ? x - cx : out / 2 == 1 ? y - cy : z - cz;
                if (!open || from * step < 0) continue;
                if (nx < firstX || nx >= firstX + XS || nz < firstZ || nz >= firstZ + ZS || ny < -1 || ny > ys)
                    continue;
                if (!inside(planes, nx, ny, nz, ex, ey, ez, ys, slack)) continue;
                var next = List.of(nx, ny, nz);
                if (!ways.containsKey(next)) order.add(next);
                ways.merge(next, 1 << (out ^ 1), (a, b) -> a | b);
            }
        }
        return result;
    }

    private static boolean inside(
            float[][] planes, int x, int y, int z, double ex, double ey, double ez, int ys, float slack) {
        for (var p : planes) {
            // The layers above and below the world have no outer bound.
            if (y < 0 && p[1] < 0 || y == ys && p[1] > 0) continue;
            double sum = p[3] + slack * (Math.abs(p[0]) + Math.abs(p[1]) + Math.abs(p[2]));
            sum += p[0] * ((x + (p[0] > 0 ? 1 : 0)) * 16 - ex)
                    + p[1] * ((y + (p[1] > 0 ? 1 : 0)) * 16 - ey)
                    + p[2] * ((z + (p[2] > 0 ? 1 : 0)) * 16 - ez);
            if (sum < 0) return false;
        }
        return true;
    }
}
