package dev.kxnar.bta;

import dev.kxnar.bta.mesh.*;
import java.nio.ByteBuffer;
import java.util.*;
import static dev.kxnar.bta.mesh.Section.*;

final class SectionTests {
    // Completion of a Future precedes the worker returning to its
    // SynchronousQueue. Do not assume that two immediate offers span that gap.
    private static void build(MeshLane lane,Section section,boolean packed) {
        long start=System.nanoTime();
        while (!lane.build(section,packed)) {
            if (System.nanoTime()-start>=1_000_000_000L) throw new AssertionError("mesh worker busy, packed="+packed);
            java.util.concurrent.locks.LockSupport.parkNanos(100_000);
        }
    }

    static void run() {
        var random = new Random(313);
        var mask = new boolean[16384];
        mask[144] = true;
        var chunk = new short[4096];
        for (int bits = 0; bits < 16; bits++) {
            Arrays.fill(chunk, (short)32);
            for (int group = 0; group < 4; group++)
                if ((bits & 1 << group) != 0) chunk[group*1024 + random.nextInt(1024)] = (short)(144 | 0xc000);
            assert TickBands.flags(chunk, mask) == bits;
        }
        assert TickBands.flags(null, mask) == 0;
        MeshLane lane = new MeshLane();
        var single = new Output();
        var packed = new Packed();
        var direct = ByteBuffer.allocateDirect(2097152);
        var joined = ByteBuffer.allocate(2097152);
        var corners = List.of(new Vertex(0,0,0,0,1), new Vertex(1,0,0,1,1),
                new Vertex(1,1,0,1,0), new Vertex(0,1,0,0,0));
        int[] steps = {-Y,Y,-Z,Z,-1,1};
        List<Face> faces = new ArrayList<>();
        for (int step : steps) {
            int left = Math.abs(step) == 1 ? Z : 1;
            int up = Math.abs(step) == Y ? Z : Y;
            faces.add(new Face(step, up, left, (byte)0, (byte)127, (byte)0, corners));
        }
        var shapes = new Shape[256];
        var shape = new Shape(true, faces);
        for (int pass = 0; pass <= 64; pass++) {
            byte[] cells = new byte[SIZE], light = new byte[SIZE];
            random.nextBytes(light);
            for (int p = 0; p < cells.length; p++)
                if (random.nextInt(64) < pass) cells[p] = (byte)255;
            int expected = 0;
            for (int y = 1; y <= 16; y++) for (int z = 1; z <= 16; z++) for (int x = 1; x <= 16; x++) {
                int p = Y*y + Z*z + x;
                if (cells[p] != 0) for (int d : steps) if (cells[p+d] == 0) expected++;
            }
            shapes[255] = shape;
            var section = new Section(-16, 96, 16, (pass&1) == 0, cells, light, shapes);
            Arrays.fill(cells, (byte)0);
            Arrays.fill(light, (byte)0);
            shapes[255] = null;
            if (!section.mesh(0, 16, single) || single.size() != expected*168) throw new AssertionError("face count");
            build(lane,section,false);
            joined.clear();
            lane.write(joined);
            if (joined.flip().mismatch(single.view()) != -1) throw new AssertionError("mesh merge order");
            if (!section.pack(0,16,packed) || packed.storage()>expected*8 || packed.size()!=expected*168)
                throw new AssertionError("compressed size");
            direct.clear().position(7);
            packed.write(direct);
            if (direct.flip().position(7).mismatch(single.view()) != -1) throw new AssertionError("packed bytes");
            build(lane,section,true);
            joined.clear();
            lane.write(joined);
            if (joined.flip().mismatch(single.view()) != -1) throw new AssertionError("packed merge order");
        }
        var cells=new byte[SIZE];
        var lights=new byte[SIZE];
        Arrays.fill(lights,(byte)0xeb);
        Arrays.fill(cells,(byte)255);
        shapes[255]=shape;
        Arrays.fill(cells,10*Y,11*Y,(byte)0);
        var plane=new Section(496,128,-1024,false,cells,lights,shapes);
        assert plane.pack(0,16,packed) && plane.mesh(0,16,single);
        assert packed.storage()==32*8 && packed.size()==512*168;
        packed.write(joined.clear());
        assert joined.flip().mismatch(single.view())==-1;
        Arrays.fill(lights,(byte)0x80);
        for (int x=1;x<=16;x++) lights[10*Y+Z+x]=(byte)x;
        var interrupted=new Section(-512,96,1008,true,cells,lights,shapes);
        assert interrupted.pack(0,16,packed) && interrupted.mesh(0,16,single);
        assert packed.storage()>32*8;
        packed.write(joined.clear());
        assert joined.flip().mismatch(single.view())==-1;
        System.out.println("Packed faces, flat runs, varying corner light and exact direct/heap expansion passed");
        System.out.println("Tick bands, immutable snapshots, exact face counts and split ordering passed");
    }
}
