package dev.kxnar.bta;

import dev.kxnar.bta.audio.PcmPages;
import dev.kxnar.bta.entity.MovingEntityGrid;
import dev.kxnar.bta.entity.ParticleList;
import dev.kxnar.bta.lighting.UnlitLavaTests;
import dev.kxnar.bta.mesh.DrawEntries;
import dev.kxnar.bta.mesh.TerrainViewTests;
import dev.kxnar.bta.save.FreeSectorIndex;
import dev.kxnar.bta.save.SaveQueue;
import dev.kxnar.bta.site.LoadTests;
import dev.kxnar.bta.site.OrderTests;
import dev.kxnar.bta.texture.PixelCopy;
import dev.kxnar.bta.vk.RecipesTests;
import dev.kxnar.bta.world.PortalRange;
import dev.kxnar.bta.world.StableTickArea;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedList;
import java.util.List;
import java.util.Queue;
import java.util.Random;

public final class Tests {
    static void fill(LongOpenHashSet set, int x, int z) {
        set.clear();
        for (int dx = -9; dx <= 9; dx++)
            for (int dz = -9; dz <= 9; dz++) set.add(((long) (x + dx) & 0xffffffffL) | ((long) (z + dz) << 32));
    }

    public static void main(String[] args) throws Exception {
        VulkanAudit.run();
        EngineTests.run();
        VisibilityTests.run();
        TerrainViewTests.run();
        LifecycleTests.run();
        NeonLifecycleTests.run();
        byte[] scratch = PcmPages.packet(8192);
        Arrays.fill(scratch, (byte) 41);
        assert PcmPages.packet(8192) == scratch && Arrays.equals(scratch, new byte[8192]);
        assert PcmPages.packet(8193) != scratch;
        assert PcmPages.packet(262145) != PcmPages.packet(262145);
        var pages = new PcmPages();
        pages.add(null);
        assert pages.length() == -1 && pages.join() == null;
        pages.add(new byte[0]);
        assert pages.length() == 0 && pages.join().length == 0;
        pages.add(new byte[] {1, 2});
        pages.add(null);
        pages.add(new byte[] {3});
        assert Arrays.equals(pages.join(), new byte[] {1, 2, 3});
        assert !PortalRange.outside(-1, 0, 0.5, 0.5, -1);
        assert !PortalRange.outside(1, 0, Double.NaN, 0.5, 1);
        assert PortalRange.outside(1, 0, 0.5, 0.5, 256);
        assert !PortalRange.outside(1, 0, 0.5, 0.5, Math.nextUp(256.0));
        var portalRandom = new Random(222);
        for (int i = 0; i < 12000; i++) {
            int cx = portalRandom.nextInt(4000000) - 2000000, cz = portalRandom.nextInt(4000000) - 2000000;
            double x = cx * 16 + portalRandom.nextDouble() * 272 - 128,
                    z = cz * 16 + portalRandom.nextDouble() * 272 - 128;
            double nearest = Double.POSITIVE_INFINITY;
            for (int tx = 0; tx < 16; tx++)
                for (int tz = 0; tz < 16; tz++) {
                    double dx = cx * 16 + tx + 0.5 - x, dz = cz * 16 + tz + 0.5 - z;
                    nearest = Math.min(nearest, dx * dx + dz * dz);
                }
            assert !PortalRange.outside(cx, cz, x, z, Math.nextUp(nearest));
        }
        ArchiveTest.run();
        AtlasTests.run();
        StreamTests.run();
        OrderTests.run();
        LoadTests.run();
        UnlitLavaTests.run();
        RegionReadTests.run();
        NbtScratchTests.run();
        CompressionPageTests.run();
        BaseTerrainTests.run();
        DiceTests.run();
        AnimationTests.run();
        BiomePlanesTests.run();
        SectionTests.run();
        WireTests.run();
        CompatTests.run();
        PaceTests.run();
        RecipesTests.run();
        var ranges = new Random(971);
        for (int i = 0; i < 300000; i++) {
            double x = ranges.nextInt(64000000) - 32000000;
            double a = x - (i % 5 == 0 ? 0 : ranges.nextDouble() * 20);
            double b = x + (i % 3 == 0 ? 0 : ranges.nextDouble() * 20);
            int mask = MovingEntityGrid.coverage(a, b);
            assert (mask & MovingEntityGrid.coverage(a, a)) != 0;
            assert (mask & MovingEntityGrid.coverage(b, b)) != 0;
            assert (mask & MovingEntityGrid.coverage(x, x)) != 0;
            assert (MovingEntityGrid.coverage(a, x) & MovingEntityGrid.coverage(x, b)) != 0;
        }
        assert MovingEntityGrid.coverage(-.001, 0) == 32769;
        assert MovingEntityGrid.coverage(15.25, 17) == 32771;
        assert MovingEntityGrid.coverage(-16, -2) == 32767;
        assert MovingEntityGrid.coverage(0, 1) == 3;
        assert MovingEntityGrid.coverage(0.5, 0.5) == 1;
        assert MovingEntityGrid.coverage(0, 16) == 65535;
        assert MovingEntityGrid.coverage(0, Double.NaN) == 65535;
        assert MovingEntityGrid.coverage(1, -1) == 65535;
        assert MovingEntityGrid.coverage(-Double.MAX_VALUE, Double.MAX_VALUE) == 65535;
        System.out.println("Conservative moving-item cells and 300,000 signed intervals passed");
        Random r = new Random(12345);
        FreeSectorIndex sectors = new FreeSectorIndex(32);
        ArrayList<Boolean> regular = new ArrayList<>();
        for (int i = 0; i < 50000; i++) {
            if (i % 19 == 0) {
                sectors.add(false);
                regular.add(false);
            } else {
                int k = r.nextInt(regular.size());
                boolean free = r.nextInt(20) == 0;
                assert sectors.set(k, free) == regular.set(k, free);
            }
            assert sectors.indexOf(true) == regular.indexOf(true);
        }
        System.out.println("Region free-sector indices passed");
        ParticleList<Integer> layer = new ParticleList<>();
        ArrayList<Integer> expected = new ArrayList<>();
        for (int pass = 0; pass < 500; pass++) {
            for (int j = 0; j < 400; j++) {
                layer.add(j);
                expected.add(j);
            }
            for (int i = 0; i < expected.size(); i++) {
                assert expected.get(i).equals(layer.get(i));
                if (r.nextBoolean()) {
                    assert expected.remove(i).equals(layer.remove(i));
                    i--;
                }
                if (r.nextInt(47) == 0 && !expected.isEmpty()) {
                    int k = r.nextInt(expected.size());
                    assert expected.remove(k).equals(layer.remove(k));
                    layer.add(-1);
                    expected.add(-1);
                }
                assert layer.size() == expected.size();
            }
            if (pass % 13 == 0) {
                layer.clear();
                expected.clear();
            }
            layer.compact();
            assert expected.equals(layer);
        }
        System.out.println("Particle tick order and compaction passed");
        for (var order : List.of(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            BufferedImage image = new BufferedImage(157, 109, BufferedImage.TYPE_INT_ARGB);
            for (int i = 0; i < 157; i++) for (int j = 0; j < 109; j++) image.setRGB(i, j, r.nextInt());
            var crop = image.getSubimage(7, 4, 113, 82);
            ByteBuffer output = ByteBuffer.allocateDirect(4 * 157 * 109).order(order);
            PixelCopy.write(crop, output);
            output.order(ByteOrder.BIG_ENDIAN);
            for (int j = 0; j < 82; j++)
                for (int i = 0; i < 113; i++) assert output.getInt() == Integer.rotateLeft(crop.getRGB(i, j), 8);
            assert !output.hasRemaining();
        }
        StableTickArea centre = new StableTickArea();
        LongOpenHashSet stock = new LongOpenHashSet(), cached = new LongOpenHashSet();
        int x = 0, z = 0, hits = 0;
        for (int i = 0; i < 5000; i++) {
            if (i % 13 == 0) {
                x = r.nextInt();
                z = r.nextInt();
            }
            if (i % 103 == 0) {
                centre.invalidate();
                stock.clear();
                cached.clear();
            }
            fill(stock, x, z);
            if (!centre.reuse(x, z, cached.size())) fill(cached, x, z);
            else hits++;
            assert Arrays.equals(stock.toLongArray(), cached.toLongArray());
        }
        assert hits > 4000;
        SaveQueue<Object> saves = new SaveQueue<>(Object.class);
        Queue<Object> baseline = new LinkedList<>();
        Object[] pool = new Object[128];
        Arrays.setAll(pool, i -> new Object());
        for (int i = 0; i < 50000; i++) {
            Object entry = pool[r.nextInt(pool.length)];
            assert saves.contains(entry) == baseline.contains(entry);
            saves.add(entry);
            baseline.add(entry);
            if (baseline.size() > 48) assert saves.remove() == baseline.remove();
            assert Arrays.equals(saves.toArray(), baseline.toArray());
        }
        var drawn = new DrawEntries<Object>();
        var ordered = new ArrayList<Object>();
        for (int i = 0; i < 50000; i++) {
            var entry = pool[r.nextInt(pool.length)];
            if (ordered.contains(entry)) assert drawn.remove(entry) == ordered.remove(entry);
            else {
                drawn.add(entry);
                ordered.add(entry);
            }
            assert drawn.size() == ordered.size();
        }
        drawn.add(pool[0]);
        ordered.add(pool[0]);
        drawn.add(pool[0]);
        ordered.add(pool[0]);
        assert drawn.equals(ordered);
        System.out.println("Archive, pixels, tick order and FIFO tests passed");
    }
}
