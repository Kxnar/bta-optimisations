package dev.kxnar.bta;

import java.util.*;
import java.awt.image.BufferedImage;
import java.nio.*;
import net.minecraft.core.world.pos.ChunkPos;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

public final class Tests {
    static void fill(LongOpenHashSet set, int x, int z) {
        set.clear();
        for (int dx = -9; dx <= 9; dx++)
            for (int dz = -9; dz <= 9; dz++)
                set.add(((long)(x+dx) & 0xffffffffL) | ((long)(z+dz) << 32));
    }

    public static void main(String[] args) throws Exception {
        VulkanAudit.run();
        EngineTests.run();
        VisibilityTests.run();
        LifecycleTests.run();
        NeonLifecycleTests.run();
        dev.kxnar.bta.mesh.ResidentTest.run();
        byte[] scratch=PcmPages.packet(8192);
        Arrays.fill(scratch,(byte)41);
        assert PcmPages.packet(8192)==scratch && Arrays.equals(scratch,new byte[8192]);
        assert PcmPages.packet(8193)!=scratch;
        assert PcmPages.packet(262145)!=PcmPages.packet(262145);
        var pages=new PcmPages();
        pages.add(null);
        assert pages.length()==-1 && pages.join()==null;
        pages.add(new byte[0]);
        assert pages.length()==0 && pages.join().length==0;
        pages.add(new byte[]{1,2});
        pages.add(null);
        pages.add(new byte[]{3});
        assert Arrays.equals(pages.join(),new byte[]{1,2,3});
        var view = new ViewState();
        var projection = new org.joml.Matrix4f();
        assert !view.match(projection, 0, 0, 0);
        assert view.match(projection, 0, 0, 0);
        assert !view.match(projection, -0.0, 0, 0);
        assert !view.match(projection, Double.MIN_VALUE, 0, 0);
        projection.m12(Float.MIN_VALUE);
        assert !view.match(projection, Double.MIN_VALUE, 0, 0);
        assert view.match(projection, Double.MIN_VALUE, 0, 0);
        assert !view.match(projection, Double.NaN, 0, 0);
        assert !view.match(projection, Double.MIN_VALUE, 0, 0);
        view.invalidate();
        assert !view.match(projection, Double.MIN_VALUE, 0, 0);
        var uniforms=new UniformValues();
        assert !uniforms.repeat(0,0,0,0,0);
        assert uniforms.repeat(0,0,0,0,0);
        assert !uniforms.repeat(0,-0.0f,0,0,0);
        assert !uniforms.repeat(8,1,2,3,4);
        assert uniforms.repeat(8,1,2,3,4);
        assert !uniforms.repeat(8,1,2,3,Float.NaN);
        assert !uniforms.repeat(8,1,2,3,4);
        for (int i=14;i<17;i++) {
            var mat=new org.joml.Matrix4f();
            assert !uniforms.repeat(i,mat);
            for (int j=0;j<16;j++) {
                assert uniforms.repeat(i,mat);
                mat.set(j>>2,j&3,Float.MIN_VALUE);
                assert !uniforms.repeat(i,mat);
            }
            mat.m33(Float.POSITIVE_INFINITY);
            assert !uniforms.repeat(i,mat) && !uniforms.repeat(i,mat);
        }
        assert !PortalRange.outside(-1,0,0.5,0.5,-1);
        assert !PortalRange.outside(1,0,Double.NaN,0.5,1);
        assert PortalRange.outside(1,0,0.5,0.5,256);
        assert !PortalRange.outside(1,0,0.5,0.5,Math.nextUp(256.0));
        var portalRandom=new Random(222);
        for (int i=0;i<12000;i++) {
            int cx=portalRandom.nextInt(4000000)-2000000,cz=portalRandom.nextInt(4000000)-2000000;
            double x=cx*16+portalRandom.nextDouble()*272-128, z=cz*16+portalRandom.nextDouble()*272-128;
            double nearest=Double.POSITIVE_INFINITY;
            for (int tx=0;tx<16;tx++) for (int tz=0;tz<16;tz++) {
                double dx=cx*16+tx+0.5-x,dz=cz*16+tz+0.5-z;
                nearest=Math.min(nearest,dx*dx+dz*dz);
            }
            assert !PortalRange.outside(cx,cz,x,z,Math.nextUp(nearest));
        }
        ArchiveTest.run();
        AtlasTests.run();
        StreamTests.run();
        RegionReadTests.run();
        NbtScratchTests.run();
        RegionForecastTests.run();
        PipelineTests.run();
        CompressionPageTests.run();
        NoiseTests.run();
        ForecastTests.run();
        BaseTerrainTests.run();
        BiomePlanesTests.run();
        SectionTests.run();
        WireTests.run();
        CommandTests.run();
        var ranges=new Random(971);
        for (int i=0;i<300000;i++) {
            double x=ranges.nextInt(64000000)-32000000;
            double a=x-(i%5==0 ? 0 : ranges.nextDouble()*20);
            double b=x+(i%3==0 ? 0 : ranges.nextDouble()*20);
            int mask=ItemGrid.coverage(a,b);
            assert (mask & ItemGrid.coverage(a,a))!=0;
            assert (mask & ItemGrid.coverage(b,b))!=0;
            assert (mask & ItemGrid.coverage(x,x))!=0;
            assert (ItemGrid.coverage(a,x)&ItemGrid.coverage(x,b))!=0;
        }
        assert ItemGrid.coverage(-.001,0)==32769;
        assert ItemGrid.coverage(15.25,17)==32771;
        assert ItemGrid.coverage(-16,-2)==32767;
        assert ItemGrid.coverage(0,1)==3;
        assert ItemGrid.coverage(0.5,0.5)==1;
        assert ItemGrid.coverage(0,16)==65535;
        assert ItemGrid.coverage(0,Double.NaN)==65535;
        assert ItemGrid.coverage(1,-1)==65535;
        assert ItemGrid.coverage(-Double.MAX_VALUE,Double.MAX_VALUE)==65535;
        System.out.println("Conservative moving-item cells and 300,000 signed intervals passed");
        Random r = new Random(12345);
        Sectors sectors = new Sectors(32);
        ArrayList<Boolean> regular = new ArrayList<>();
        for (int i = 0; i < 50000; i++) {
            if (i % 19 == 0) {
                sectors.add(false); regular.add(false);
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
            for (int j = 0; j < 400; j++) { layer.add(j); expected.add(j); }
            for (int i = 0; i < expected.size(); i++) {
                assert expected.get(i).equals(layer.get(i));
                if (r.nextBoolean()) {
                    assert expected.remove(i).equals(layer.remove(i));
                    i--;
                }
                if (r.nextInt(47) == 0 && !expected.isEmpty()) {
                    int k = r.nextInt(expected.size());
                    assert expected.remove(k).equals(layer.remove(k));
                    layer.add(-1); expected.add(-1);
                }
                assert layer.size() == expected.size();
            }
            if (pass % 13 == 0) { layer.clear(); expected.clear(); }
            layer.compact();
            assert expected.equals(layer);
        }
        System.out.println("Particle tick order and compaction passed");
        var counts = new DecorationCounts();
        boolean[][] loaded = new boolean[32][32];
        int total = 0;
        for (int i = 0; i < 25000; i++) {
            int cx = r.nextInt(32), cz = r.nextInt(32);
            int delta = loaded[cx][cz] ? -1 : 1;
            loaded[cx][cz] = !loaded[cx][cz];
            counts.change(cx-16, cz-16, delta);
            total += delta;
            for (int dx = Math.max(1,cx-1); dx <= Math.min(30,cx+1); dx++)
                for (int dz = Math.max(1,cz-1); dz <= Math.min(30,cz+1); dz++) {
                    boolean ready = true;
                    for (int ox = -1; ox <= 1; ox++) for (int oz = -1; oz <= 1; oz++)
                        if ((ox|oz) != 0) ready &= loaded[dx+ox][dz+oz];
                    assert counts.incomplete(dx-16, dz-16, total) != ready;
                }
        }
        counts.invalidate();
        assert !counts.incomplete(0,0,total);
        counts.clear();
        assert counts.incomplete(0,0,0);
        System.out.println("Decoration counts passed");
        for (var order : List.of(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            BufferedImage image = new BufferedImage(157, 109, BufferedImage.TYPE_INT_ARGB);
            for (int i = 0; i < 157; i++) for (int j = 0; j < 109; j++) image.setRGB(i, j, r.nextInt());
            var crop = image.getSubimage(7, 4, 113, 82);
            ByteBuffer output = ByteBuffer.allocateDirect(4*157*109).order(order);
            Pixels.write(crop, output);
            output.order(ByteOrder.BIG_ENDIAN);
            for (int j = 0; j < 82; j++) for (int i = 0; i < 113; i++)
                assert output.getInt() == Integer.rotateLeft(crop.getRGB(i, j), 8);
            assert !output.hasRemaining();
        }
        StableCentre centre = new StableCentre();
        LongOpenHashSet stock = new LongOpenHashSet(), cached = new LongOpenHashSet();
        int x = 0, z = 0, hits = 0;
        for (int i = 0; i < 5000; i++) {
            if (i % 13 == 0) { x = r.nextInt(); z = r.nextInt(); }
            if (i % 103 == 0) { centre.invalidate(); stock.clear(); cached.clear(); }
            fill(stock, x, z);
            if (!centre.reuse(x, z, cached.size())) fill(cached, x, z);
            else hits++;
            assert Arrays.equals(stock.toLongArray(), cached.toLongArray());
        }
        assert hits > 4000;
        Requests q = new Requests();
        List<ChunkPos> ref = new ArrayList<>();
        SaveQueue<Object> saves = new SaveQueue<>(Object.class);
        Queue<Object> baseline = new LinkedList<>();
        Object[] pool = new Object[128];
        Arrays.setAll(pool, i -> new Object());
        for (int i = 0; i < 50000; i++) {
            ChunkPos p = new ChunkPos(r.nextInt(15)-7, r.nextInt(15)-7);
            assert q.contains(p) == ref.contains(p);
            if (!q.contains(p) || i % 43 == 0) { q.add(new ChunkPos(p)); ref.add(new ChunkPos(p)); }
            if (i % 11 == 0) { q.removeIf(c -> c.x == p.x); ref.removeIf(c -> c.x == p.x); }
            if (i % 3 == 0 && !ref.isEmpty()) assert ref.remove(0).equals(q.remove(0));
            assert ref.equals(q);
            Object entry = pool[r.nextInt(pool.length)];
            assert saves.contains(entry) == baseline.contains(entry);
            saves.add(entry);
            baseline.add(entry);
            if (baseline.size() > 48) assert saves.remove() == baseline.remove();
            assert Arrays.equals(saves.toArray(), baseline.toArray());
        }
        q.clear();
        for (var item : ref) assert !q.contains(item);
        var residents=new Requests.Residents();
        var present=new java.util.HashSet<ChunkPos>();
        ref.clear();
        for (int i=0;i<20000;i++) {
            var p=new ChunkPos(r.nextInt(20)-10,r.nextInt(20)-10);
            if (i%197==0) { residents.clear(); present.clear(); }
            if (i%3==0) { residents.add(p); present.add(p); }
            if (i%7==0) { residents.remove(p.x,p.z); present.remove(p); }
            q.add(p);
            ref.add(p);
            if (i%5==0) {
                assert residents.prune(q)==ref.removeIf(present::contains);
                assert !residents.prune(q);
                assert q.equals(ref);
                if (!q.isEmpty()) assert ref.remove(0).equals(q.remove(0));
            }
            if (i%100==0) { q.clear(); ref.clear(); }
        }
        var drawn = new DrawEntries<Object>();
        var ordered = new ArrayList<Object>();
        for (int i = 0; i < 50000; i++) {
            var entry = pool[r.nextInt(pool.length)];
            if (ordered.contains(entry)) assert drawn.remove(entry) == ordered.remove(entry);
            else { drawn.add(entry); ordered.add(entry); }
            assert drawn.size() == ordered.size();
        }
        drawn.add(pool[0]); ordered.add(pool[0]);
        drawn.add(pool[0]); ordered.add(pool[0]);
        assert drawn.equals(ordered);
        System.out.println("Archive, pixels, tick order and FIFO tests passed");
    }
}
