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
        ArchiveTest.run();
        StreamTests.run();
        Random r = new Random(12345);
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
        System.out.println("Archive, pixels, tick order and FIFO tests passed");
    }
}
