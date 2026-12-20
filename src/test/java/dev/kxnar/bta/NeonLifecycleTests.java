package dev.kxnar.bta;

import java.awt.image.*;
import java.io.*;
import java.lang.reflect.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;
import net.minecraft.core.world.noise.ImprovedPerlinNoise;

final class NeonLifecycleTests {
    static void run() throws Exception {
        testPerlinBitExact();
        testPngFastAndColorCache();
        testPinnedPngs();
        testPixelsFullAndSubimage();
        testPreparedDigest();
        System.out.println("Perlin bit-exact, PngFast, ColorCache, Pixels and PreparedFile tests passed");
    }

    private static void testPerlinBitExact() throws Exception {
        Field pField = ImprovedPerlinNoise.class.getDeclaredField("p");
        pField.setAccessible(true);
        for (var type : ImprovedPerlinNoise.LegacyNoiseType.values()) {
            var stock = new ImprovedPerlinNoise(new Random(777L + type.ordinal()), type);
            int[] p = (int[]) pField.get(stock);
            double[][] coords = {
                {0, 0, 0}, {-17.25, 3.5, 42.125}, {109.0134, -256.7, -0.001},
                {123456.78, 64.0, -98765.43}, {-32000000,0,32000000},
                {68719476736.0, -68719476736.0, -68719476800.0}
            };
            int[][] dims = {{1,1,1}, {16, 1, 16}, {16, 16, 1}, {5, 33, 5}, {5, 17, 5}};
            for (double[] c : coords) {
                for (int[] d : dims) {
                    int n = d[0] * d[1] * d[2];
                    double[] expected = new double[n];
                    double[] actual = new double[n];
                    var rng = new Random(13);
                    for (int i = 0; i < n; i++) expected[i] = actual[i] = rng.nextDouble() - 0.5;
                    stock.addRegion(expected, c[0], c[1], c[2], d[0], d[1], d[2], 0.03125, 0.0625, 0.03125, 1.5);
                    PerlinFast.addRegion(p, stock.xo, stock.yo, stock.zo,
                            type.handleEdgeCaseY, type.handleEdgeCaseZ, type.doFarLands,
                            actual, c[0], c[1], c[2], d[0], d[1], d[2], 0.03125, 0.0625, 0.03125, 1.5);
                    for (int i = 0; i < n; i++) {
                        if (Double.doubleToRawLongBits(expected[i]) != Double.doubleToRawLongBits(actual[i])) {
                            throw new AssertionError("Perlin drift type=" + type + " i=" + i
                                    + " expected=" + expected[i] + " actual=" + actual[i]);
                        }
                    }
                }
            }
        }
    }

    private static byte[] encodePng(BufferedImage img) throws IOException {
        var out = new ByteArrayOutputStream();
        assert ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private static void testPngFastAndColorCache() throws Exception {
        var rng = new Random(42);
        for (int type : new int[]{BufferedImage.TYPE_INT_ARGB, BufferedImage.TYPE_3BYTE_BGR, BufferedImage.TYPE_BYTE_INDEXED}) {
            var img = new BufferedImage(32, 24, type);
            for (int y = 0; y < 24; y++) for (int x = 0; x < 32; x++) img.setRGB(x, y, rng.nextInt());
            byte[] raw = encodePng(img);
            var expected = ImageIO.read(new ByteArrayInputStream(raw));
            var fast = PngFast.decode(raw);
            if (type==BufferedImage.TYPE_BYTE_INDEXED) { assert fast==null; continue; }
            byte[] bad=raw.clone();
            bad[bad.length-1]^=1;
            assert PngFast.decode(bad)==null;
            assert fast != null && fast.width() == 32 && fast.height() == 24;
            assert Arrays.equals(expected.getRGB(0, 0, 32, 24, null, 0, 32), fast.argb());
        }
        // Grayscale must fall back cleanly (returns null).
        var gray = new BufferedImage(16, 16, BufferedImage.TYPE_BYTE_GRAY);
        for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) gray.setRGB(x, y, 0xFF808080);
        assert PngFast.decode(encodePng(gray)) == null;
        assert PngFast.decode(new byte[]{1, 2, 3, 4}) == null;

        // ColorCache 1x1 and 256x256 bit-exactness.
        var one = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        one.setRGB(0, 0, 0xFF336699);
        int[] onePx = ColorCache.decodePixels(encodePng(one), "1x1.png");
        assert onePx.length == 65536 && onePx[0] == 0xFF336699 && onePx[65535] == 0xFF336699;

        var cm = new BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 256; y++) for (int x = 0; x < 256; x++) cm.setRGB(x, y, rng.nextInt());
        byte[] cmRaw = encodePng(cm);
        int[] cmPx = ColorCache.decodePixels(cmRaw, "256.png");
        var cmRef = ImageIO.read(new ByteArrayInputStream(cmRaw));
        for (int x = 0; x < 256; x++) for (int y = 0; y < 256; y++)
            assert cmPx[y << 8 | x] == cmRef.getRGB(x, y);
    }

    private static void testPinnedPngs() throws Exception {
        var path=Paths.get(ImprovedPerlinNoise.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        int count=0, menu=0;
        long pixels=0;
        try (var jar=new java.util.zip.ZipFile(path.toFile())) {
            var entries=jar.entries();
            while (entries.hasMoreElements()) {
                var entry=entries.nextElement();
                if (!entry.getName().endsWith(".png") || entry.getSize()>1048576) continue;
                byte[] raw;
                try (var file=jar.getInputStream(entry)) { raw=file.readAllBytes(); }
                var fast=PngFast.decode(raw);
                if (fast==null) continue;
                var stock=ImageIO.read(new ByteArrayInputStream(raw));
                int w=fast.width(), h=fast.height();
                if (stock==null || w!=stock.getWidth() || h!=stock.getHeight()
                        || !Arrays.equals(fast.argb(),stock.getRGB(0,0,w,h,null,0,w)))
                    throw new AssertionError("PNG mismatch "+entry.getName());
                count++;
                pixels+=(long)w*h;
                if (entry.getName().startsWith("bg/")) menu++;
            }
        }
        assert menu==33 && count>menu;
        System.out.println("Matched "+count+" pinned PNGs including "+menu+" menu images and "+pixels+" pixels total");
    }

    private static void testPixelsFullAndSubimage() {
        var rng = new Random(123);
        for (int type : new int[]{BufferedImage.TYPE_INT_ARGB, BufferedImage.TYPE_3BYTE_BGR, BufferedImage.TYPE_4BYTE_ABGR}) {
            var full = new BufferedImage(64, 32, type);
            for (int y = 0; y < 32; y++) for (int x = 0; x < 64; x++) full.setRGB(x, y, rng.nextInt());
            var crop=full.getSubimage(7,5,40,20);
            ByteBuffer cropped=ByteBuffer.allocate(40*20*4);
            Pixels.write(crop,cropped);
            for (int y=0;y<20;y++) for (int x=0;x<40;x++)
                assert cropped.getInt()==Integer.rotateLeft(full.getRGB(7+x,5+y),8);
            for (var order : List.of(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
                ByteBuffer out = ByteBuffer.allocateDirect(64 * 32 * 4).order(order);
                Pixels.write(full, out);
                assert out.order() == order && out.position() == 0 && out.limit() == 64 * 32 * 4;
                for (int y = 0; y < 32; y++) for (int x = 0; x < 64; x++) {
                    int c = full.getRGB(x, y);
                    assert out.get() == (byte) ((c >> 16) & 0xFF);
                    assert out.get() == (byte) ((c >> 8) & 0xFF);
                    assert out.get() == (byte) (c & 0xFF);
                    assert out.get() == (byte) ((c >> 24) & 0xFF);
                }
            }
        }
    }

    private static void testPreparedDigest() throws Exception {
        var dir = Files.createTempDirectory("prepared-digest-");
        try {
            byte[] largeSource = new byte[40000];
            new Random(7).nextBytes(largeSource);
            var cache = new PreparedFile(dir, false, "digest-test", largeSource);
            var cache2 = new PreparedFile(dir, false, "digest-test", largeSource);
            var cache3 = new PreparedFile(dir, false, "digest-test", largeSource);
            assert Arrays.equals(cache.keyCopy(), cache2.keyCopy());
            assert Arrays.equals(cache.keyCopy(), cache3.keyCopy());
            byte[] payload = new byte[4096];
            new Random(5).nextBytes(payload);
            cache.write(payload);
            assert Arrays.equals(payload, cache3.read());
        } finally {
            try (var files = Files.walk(dir)) {
                for (var f : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(f);
            }
        }
    }
}
