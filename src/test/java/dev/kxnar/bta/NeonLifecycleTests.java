package dev.kxnar.bta;

import dev.kxnar.bta.cache.CacheFile;
import dev.kxnar.bta.save.WriteFence;
import dev.kxnar.bta.texture.ColormapCache;
import dev.kxnar.bta.texture.MipmapGenerator;
import dev.kxnar.bta.texture.PixelCopy;
import dev.kxnar.bta.texture.PngDecoder;
import dev.kxnar.bta.worldgen.PerlinNoise;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import net.minecraft.core.world.noise.ImprovedPerlinNoise;

final class NeonLifecycleTests {
    static void run() throws Exception {
        testPerlinBitExact();
        testPngFastAndColorCache();
        testPinnedPngs();
        testPixelsFullAndSubimage();
        testPreparedDigest();
        testMipmapBitExact();
        testColorCacheBundleAndFence();
        System.out.println(
                "Perlin bit-exact, PngFast, ColorCache bundle, Pixels, MipmapFast, WriteFence and PreparedFile tests"
                        + " passed");
    }

    private static void testPerlinBitExact() throws Exception {
        Field pField = ImprovedPerlinNoise.class.getDeclaredField("p");
        pField.setAccessible(true);
        for (var type : ImprovedPerlinNoise.LegacyNoiseType.values()) {
            var stock = new ImprovedPerlinNoise(new Random(777L + type.ordinal()), type);
            int[] p = (int[]) pField.get(stock);
            double[][] coords = {
                {0, 0, 0},
                {-17.25, 3.5, 42.125},
                {109.0134, -256.7, -0.001},
                {123456.78, 64.0, -98765.43},
                {-32000000, 0, 32000000},
                {68719476736.0, -68719476736.0, -68719476800.0}
            };
            int[][] dims = {{1, 1, 1}, {16, 1, 16}, {16, 16, 1}, {5, 33, 5}, {5, 17, 5}};
            for (double[] c : coords) {
                for (int[] d : dims)
                    for (double scale : new double[] {0.03125, 0.0, -0.625, 1, 128, 684.412}) {
                        int n = d[0] * d[1] * d[2];
                        double[] expected = new double[n];
                        double[] actual = new double[n];
                        var rng = new Random(13);
                        for (int i = 0; i < n; i++) expected[i] = actual[i] = rng.nextDouble() - 0.5;
                        stock.addRegion(expected, c[0], c[1], c[2], d[0], d[1], d[2], scale, 2 * scale, scale, 1.5);
                        PerlinNoise.addRegion(
                                p,
                                stock.xo,
                                stock.yo,
                                stock.zo,
                                type.handleEdgeCaseY,
                                type.handleEdgeCaseZ,
                                type.doFarLands,
                                actual,
                                c[0],
                                c[1],
                                c[2],
                                d[0],
                                d[1],
                                d[2],
                                scale,
                                2 * scale,
                                scale,
                                1.5);
                        for (int i = 0; i < n; i++) {
                            if (Double.doubleToRawLongBits(expected[i]) != Double.doubleToRawLongBits(actual[i])) {
                                throw new AssertionError("Perlin drift type=" + type + " i=" + i + " expected="
                                        + expected[i] + " actual=" + actual[i]);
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
        for (int type :
                new int[] {BufferedImage.TYPE_INT_ARGB, BufferedImage.TYPE_3BYTE_BGR, BufferedImage.TYPE_BYTE_INDEXED
                }) {
            var img = new BufferedImage(32, 24, type);
            for (int y = 0; y < 24; y++) for (int x = 0; x < 32; x++) img.setRGB(x, y, rng.nextInt());
            byte[] raw = encodePng(img);
            var expected = ImageIO.read(new ByteArrayInputStream(raw));
            var fast = PngDecoder.decode(raw);
            if (type == BufferedImage.TYPE_BYTE_INDEXED) {
                assert fast == null;
                continue;
            }
            byte[] bad = raw.clone();
            bad[bad.length - 1] ^= 1;
            assert PngDecoder.decode(bad) == null;
            assert fast != null && fast.width() == 32 && fast.height() == 24;
            assert Arrays.equals(expected.getRGB(0, 0, 32, 24, null, 0, 32), fast.argb());
        }
        // Grayscale must fall back cleanly (returns null).
        var gray = new BufferedImage(16, 16, BufferedImage.TYPE_BYTE_GRAY);
        for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) gray.setRGB(x, y, 0xFF808080);
        assert PngDecoder.decode(encodePng(gray)) == null;
        assert PngDecoder.decode(new byte[] {1, 2, 3, 4}) == null;

        // ColormapCache 1x1 and 256x256 bit-exactness.
        var one = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        one.setRGB(0, 0, 0xFF336699);
        int[] onePx = ColormapCache.decodePixels(encodePng(one), "1x1.png");
        assert onePx.length == 65536 && onePx[0] == 0xFF336699 && onePx[65535] == 0xFF336699;

        var cm = new BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 256; y++) for (int x = 0; x < 256; x++) cm.setRGB(x, y, rng.nextInt());
        byte[] cmRaw = encodePng(cm);
        int[] cmPx = ColormapCache.decodePixels(cmRaw, "256.png");
        var cmRef = ImageIO.read(new ByteArrayInputStream(cmRaw));
        for (int x = 0; x < 256; x++) for (int y = 0; y < 256; y++) assert cmPx[y << 8 | x] == cmRef.getRGB(x, y);
    }

    private static void testPinnedPngs() throws Exception {
        var path = Paths.get(ImprovedPerlinNoise.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        int count = 0, menu = 0;
        long pixels = 0;
        try (var jar = new ZipFile(path.toFile())) {
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (!entry.getName().endsWith(".png") || entry.getSize() > 1048576) continue;
                byte[] raw;
                try (var file = jar.getInputStream(entry)) {
                    raw = file.readAllBytes();
                }
                var fast = PngDecoder.decode(raw);
                if (fast == null) continue;
                var stock = ImageIO.read(new ByteArrayInputStream(raw));
                int w = fast.width(), h = fast.height();
                if (stock == null
                        || w != stock.getWidth()
                        || h != stock.getHeight()
                        || !Arrays.equals(fast.argb(), stock.getRGB(0, 0, w, h, null, 0, w)))
                    throw new AssertionError("PNG mismatch " + entry.getName());
                count++;
                pixels += (long) w * h;
                if (entry.getName().startsWith("bg/")) menu++;
            }
        }
        assert menu == 33 && count > menu;
        System.out.println(
                "Matched " + count + " pinned PNGs including " + menu + " menu images and " + pixels + " pixels total");
    }

    private static void testPixelsFullAndSubimage() {
        var rng = new Random(123);
        for (int type :
                new int[] {BufferedImage.TYPE_INT_ARGB, BufferedImage.TYPE_3BYTE_BGR, BufferedImage.TYPE_4BYTE_ABGR}) {
            var full = new BufferedImage(64, 32, type);
            for (int y = 0; y < 32; y++) for (int x = 0; x < 64; x++) full.setRGB(x, y, rng.nextInt());
            var crop = full.getSubimage(7, 5, 40, 20);
            ByteBuffer cropped = ByteBuffer.allocate(40 * 20 * 4);
            PixelCopy.write(crop, cropped);
            for (int y = 0; y < 20; y++)
                for (int x = 0; x < 40; x++)
                    assert cropped.getInt() == Integer.rotateLeft(full.getRGB(7 + x, 5 + y), 8);
            for (var order : List.of(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
                ByteBuffer out = ByteBuffer.allocateDirect(64 * 32 * 4).order(order);
                PixelCopy.write(full, out);
                assert out.order() == order && out.position() == 0 && out.limit() == 64 * 32 * 4;
                for (int y = 0; y < 32; y++)
                    for (int x = 0; x < 64; x++) {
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
            var cache = new CacheFile(dir, false, "digest-test", largeSource);
            var cache2 = new CacheFile(dir, false, "digest-test", largeSource);
            var cache3 = new CacheFile(dir, false, "digest-test", largeSource);
            assert Arrays.equals(cache.keyCopy(), cache2.keyCopy());
            assert Arrays.equals(cache.keyCopy(), cache3.keyCopy());
            byte[] payload = new byte[4096];
            new Random(5).nextBytes(payload);
            cache.write(payload);
            assert Arrays.equals(payload, cache3.read());
            int[] ints = new int[4096];
            var rng = new Random(99);
            for (int i = 0; i < ints.length; i++) ints[i] = rng.nextInt();
            var ic1 = CacheFile.forInts(dir, "menu-", 24, 6, 1 << 20, "mip-test", ints, ints.length);
            var ic2 = CacheFile.forInts(dir, "menu-", 24, 6, 1 << 20, "mip-test", ints, ints.length);
            assert Arrays.equals(ic1.keyCopy(), ic2.keyCopy());
            ints[1234] ^= 1;
            var ic3 = CacheFile.forInts(dir, "menu-", 24, 6, 1 << 20, "mip-test", ints, ints.length);
            assert !Arrays.equals(ic1.keyCopy(), ic3.keyCopy());
        } finally {
            try (var files = Files.walk(dir)) {
                for (var f : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(f);
            }
        }
    }

    private static void testMipmapBitExact() {
        var rng = new Random(2026);
        int w = 64, h = 64, levels = 4;
        int[] src = new int[w * h];
        for (int i = 0; i < src.length; i++) {
            int r = rng.nextInt(5);
            src[i] = r == 0
                    ? (rng.nextInt() & 0x00FFFFFF)
                    : (r == 1
                            ? ((1 + rng.nextInt(254)) << 24) | (rng.nextInt() & 0xFFFFFF)
                            : (0xFF000000 | rng.nextInt()));
        }
        for (boolean smooth : new boolean[] {true, false}) {
            byte[] got = MipmapGenerator.buildPyramid(src, w, h, levels, smooth);
            // Reference stock algorithm from Texture.generateMipmaps
            int[] data = src.clone();
            for (int level = levels; level > 0; --level) {
                int lod = 1 << level;
                int tx = w / lod, ty = h / lod;
                for (int x = 0; x < tx; ++x)
                    for (int y = 0; y < ty; ++y) {
                        Integer nonT = null;
                        search:
                        for (int i = 0; i < lod; ++i)
                            for (int j = 0; j < lod; ++j) {
                                int c = data[w * (y * lod + j) + (x * lod + i)];
                                if ((c >> 24 & 0xFF) > 0) {
                                    nonT = c;
                                    break search;
                                }
                            }
                        if (nonT == null) continue;
                        int rgb = nonT & 0xFFFFFF;
                        for (int i = 0; i < lod; ++i)
                            for (int j = 0; j < lod; ++j) {
                                int idx = w * (y * lod + j) + (x * lod + i);
                                if ((data[idx] >> 24 & 0xFF) == 0) data[idx] = rgb;
                            }
                    }
            }
            var expected = new ByteArrayOutputStream();
            int prevW = w, nw = w, nh = h;
            for (int level = 0; level <= levels; ++level) {
                int[] next = new int[nw * nh];
                for (int y = 0; y < nh; ++y)
                    for (int x = 0; x < nw; ++x) {
                        int c;
                        if (level == 0) c = data[w * y + x];
                        else if (smooth) {
                            int x1 = x << 1, y1 = y << 1;
                            c = MipmapGenerator.blendColor(
                                    MipmapGenerator.blendColor(data[prevW * y1 + x1], data[prevW * y1 + x1 + 1]),
                                    MipmapGenerator.blendColor(
                                            data[prevW * (y1 + 1) + x1], data[prevW * (y1 + 1) + x1 + 1]));
                        } else c = data[prevW * (y << 1) + (x << 1)];
                        next[y * nw + x] = c;
                    }
                for (int c : next) {
                    expected.write((c >> 16) & 0xFF);
                    expected.write((c >> 8) & 0xFF);
                    expected.write(c & 0xFF);
                    expected.write((c >> 24) & 0xFF);
                }
                data = next;
                prevW = nw;
                nw /= 2;
                nh /= 2;
            }
            if (!Arrays.equals(got, expected.toByteArray()))
                throw new AssertionError("MipmapFast drift smooth=" + smooth);
        }
        // Also verify PngDecoder.decodeDirectRgba + get + freeRgba resets position cleanly.
        var img = new BufferedImage(32, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) for (int x = 0; x < 32; x++) img.setRGB(x, y, rng.nextInt());
        try {
            byte[] png = encodePng(img);
            int[] wh = new int[2];
            ByteBuffer direct = PngDecoder.decodeDirectRgba(png, wh);
            assert direct != null && wh[0] == 32 && wh[1] == 16;
            byte[] copy = new byte[32 * 16 * 4];
            direct.get(copy);
            PngDecoder.freeRgba(direct);
            ByteBuffer ref = ByteBuffer.allocate(32 * 16 * 4);
            PixelCopy.write(img, ref);
            assert Arrays.equals(copy, ref.array());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void testColorCacheBundleAndFence() throws Exception {
        // Verify ColormapCache bundle (menu-30.bin) round-trip + CRC rejection for non-STB colormaps.
        var dir = Files.createTempDirectory("cmap-bundle-");
        try {
            var rng = new Random(31415);
            var indexed = new BufferedImage(256, 256, BufferedImage.TYPE_BYTE_INDEXED);
            for (int y = 0; y < 256; y++) for (int x = 0; x < 256; x++) indexed.setRGB(x, y, rng.nextInt());
            var gray = new BufferedImage(256, 256, BufferedImage.TYPE_BYTE_GRAY);
            for (int y = 0; y < 256; y++)
                for (int x = 0; x < 256; x++) gray.setRGB(x, y, 0xFF000000 | (rng.nextInt(256) * 0x010101));
            byte[] raw1 = encodePng(indexed);
            byte[] raw2 = encodePng(gray);
            assert PngDecoder.decode(raw1) == null && PngDecoder.decode(raw2) == null;
            ColormapCache.resetForTest();
            int[] first1 = ColormapCache.decodeWithDirForTest(dir, raw1, "indexed.png");
            int[] first2 = ColormapCache.decodeWithDirForTest(dir, raw2, "gray.png");
            Path bundle = dir.resolve(".bta-optimisations/menu-30.bin");
            assert Files.isRegularFile(bundle);
            // Reload into clean in-memory caches and verify bit-exact match.
            ColormapCache.resetForTest();
            ColormapCache.preloadBundle(dir);
            int[] hit1 = ColormapCache.decodeWithDirForTest(dir, raw1, "indexed.png");
            int[] hit2 = ColormapCache.decodeWithDirForTest(dir, raw2, "wide.png");
            assert Arrays.equals(first1, hit1) && Arrays.equals(first2, hit2);
            // Corrupt a single byte in menu-30.bin and confirm graceful rejection + exact fallback.
            byte[] bytes = Files.readAllBytes(bundle);
            bytes[bytes.length / 2] ^= 0x55;
            Files.write(bundle, bytes);
            ColormapCache.resetForTest();
            ColormapCache.preloadBundle(dir);
            int[] recovered = ColormapCache.decodeWithDirForTest(dir, raw1, "indexed.png");
            assert Arrays.equals(first1, recovered);
        } finally {
            ColormapCache.resetForTest();
            try (var files = Files.walk(dir)) {
                for (var f : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(f);
            }
        }
        // Verify WriteFence completes cleanly with zero latch deadlock on immediate await().
        var fence = new WriteFence();
        var done = new AtomicInteger();
        for (int i = 0; i < 8; i++) {
            final int id = i;
            fence.submit(() -> {
                if (done.get() != id) throw new AssertionError("out-of-order publish");
                done.incrementAndGet();
            });
        }
        fence.await();
        assert done.get() == 8 && !fence.busy();
    }
}
