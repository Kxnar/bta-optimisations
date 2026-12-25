package dev.kxnar.bta.texture;

import dev.kxnar.bta.cache.CacheFile;
import dev.kxnar.bta.startup.StartupCacheLoader;
import java.awt.Graphics;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.CRC32C;
import javax.imageio.ImageIO;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.render.colorizer.ColorMap;
import net.minecraft.client.render.texturepack.TexturePack;

/**
 * Content-addressed colormap pixel cache with exact fast PNG decoding, bit-exact
 * nearest-neighbor upscaling for power-of-two colormaps <= 256x256, and a single
 * persistent content-addressed bundle (menu-30.bin) for all non-STB colormaps
 * (iCCP/PLTE/downscaled), preloaded off-thread during startup.
 */
public final class ColormapCache {
    public interface Resettable {
        void btaopt$clear();
    }

    private static final int BUNDLE_MAGIC = 0x434D4150; // "CMAP"
    private static final int MAX_ENTRIES = 64;
    private static final int MAX_BUNDLE_ENTRIES = 32;
    private static final int MAX_BUNDLE_BYTES = 10 << 20;
    private static final int MAX_SOURCE = 512 << 10;
    private static final byte[] RUNTIME = (System.getProperty("java.runtime.version") + "/"
                    + System.getProperty("java.vendor"))
            .getBytes(StandardCharsets.UTF_8);

    private record Key(byte[] bytes) {
        @Override
        public int hashCode() {
            return Arrays.hashCode(bytes);
        }

        @Override
        public boolean equals(Object object) {
            return object instanceof Key key && Arrays.equals(bytes, key.bytes);
        }
    }

    private static final Map<Key, int[]> CACHE = Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, int[]> eldest) {
            return size() > MAX_ENTRIES;
        }
    });
    private static final Map<Key, int[]> BUNDLE = Collections.synchronizedMap(new LinkedHashMap<>());
    private static volatile Path bundleDir;
    private static volatile boolean bundleLoaded;
    private static final AtomicBoolean FLUSH_PENDING = new AtomicBoolean();

    private ColormapCache() {}

    /** Pure read-only local disk preload of menu-30.bin (touches zero BTA classes). */
    public static void preloadBundle(Path gameDir) {
        if (gameDir == null) return;
        Path dir = gameDir.resolve(".bta-optimisations");
        bundleDir = dir;
        Path file = dir.resolve("menu-30.bin");
        try {
            if (Files.isSymbolicLink(dir) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                bundleLoaded = true;
                return;
            }
            long size = Files.size(file);
            if (size < 16 + RUNTIME.length || size > MAX_BUNDLE_BYTES) {
                bundleLoaded = true;
                return;
            }
            byte[] raw = Files.readAllBytes(file);
            if (raw.length < 16 + RUNTIME.length || raw.length > MAX_BUNDLE_BYTES) {
                bundleLoaded = true;
                return;
            }
            int body = raw.length - 4;
            ByteBuffer in = ByteBuffer.wrap(raw);
            if (crc32c(raw, body) != in.getInt(body) || in.getInt() != BUNDLE_MAGIC || in.getInt() != RUNTIME.length) {
                bundleLoaded = true;
                return;
            }
            for (byte b : RUNTIME)
                if (in.get() != b) {
                    bundleLoaded = true;
                    return;
                }
            int count = in.getInt();
            if (count < 0 || count > MAX_BUNDLE_ENTRIES) {
                bundleLoaded = true;
                return;
            }
            Map<Key, int[]> parsed = new LinkedHashMap<>(count * 2);
            for (int i = 0; i < count; i++) {
                if (in.remaining() < 4 + 4) return;
                int srcLen = in.getInt();
                if (srcLen < 8 || srcLen > MAX_SOURCE || in.remaining() < srcLen + 65536 * 4 + 4) return;
                byte[] src = new byte[srcLen];
                in.get(src);
                int[] pixels = new int[65536];
                in.asIntBuffer().get(pixels);
                in.position(in.position() + 65536 * 4);
                parsed.put(new Key(src), pixels);
            }
            if (in.remaining() != 4) return;
            synchronized (BUNDLE) {
                for (var entry : parsed.entrySet()) {
                    BUNDLE.putIfAbsent(entry.getKey(), entry.getValue());
                    CACHE.putIfAbsent(entry.getKey(), entry.getValue());
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Corrupt or unavailable cache falls back cleanly to exact ImageIO decode.
        } finally {
            bundleLoaded = true;
        }
    }

    private static int crc32c(byte[] data, int len) {
        CRC32C crc = new CRC32C();
        crc.update(data, 0, len);
        return (int) crc.getValue();
    }

    private static void ensureBundleLoaded(Path gameDir) {
        StartupCacheLoader.awaitColorBundle();
        if (!bundleLoaded && gameDir != null) preloadBundle(gameDir);
    }

    private static void scheduleBundleFlush(Path gameDir) {
        if (gameDir == null) return;
        Path dir = gameDir.resolve(".bta-optimisations");
        bundleDir = dir;
        if (!FLUSH_PENDING.compareAndSet(false, true)) return;
        if (!CacheFile.runAsync(() -> {
            FLUSH_PENDING.set(false);
            writeBundle(dir);
        })) FLUSH_PENDING.set(false);
    }

    static void writeBundle(Path dir) {
        List<Map.Entry<Key, int[]>> snapshot;
        int totalBytes = 16 + RUNTIME.length;
        synchronized (BUNDLE) {
            snapshot = new ArrayList<>(BUNDLE.size());
            for (var entry : BUNDLE.entrySet()) {
                int entryCost = 4 + entry.getKey().bytes.length + 65536 * 4;
                if (snapshot.size() >= MAX_BUNDLE_ENTRIES || totalBytes + entryCost > MAX_BUNDLE_BYTES) break;
                snapshot.add(entry);
                totalBytes += entryCost;
            }
        }
        if (snapshot.isEmpty()) return;
        ByteBuffer out = ByteBuffer.allocate(totalBytes);
        out.putInt(BUNDLE_MAGIC).putInt(RUNTIME.length).put(RUNTIME).putInt(snapshot.size());
        for (var entry : snapshot) {
            byte[] src = entry.getKey().bytes;
            out.putInt(src.length).put(src);
            out.asIntBuffer().put(entry.getValue());
            out.position(out.position() + 65536 * 4);
        }
        byte[] arr = out.array();
        out.putInt(crc32c(arr, out.position()));
        Path file = dir.resolve("menu-30.bin");
        Path staging = null;
        try {
            if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(dir);
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(file)) return;
            staging = Files.createTempFile(dir, "cmap-", ".tmp");
            Files.write(staging, arr, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            Files.move(staging, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            staging = null;
        } catch (IOException | RuntimeException ignored) {
        } finally {
            if (staging != null)
                try {
                    Files.deleteIfExists(staging);
                } catch (IOException | SecurityException ignored) {
                }
        }
    }

    public static ColorMap load(TexturePack pack, String path) {
        try (InputStream in = pack.getResourceAsStream(path)) {
            if (in == null) return null;
            byte[] raw = in.readNBytes(MAX_SOURCE + 1);
            int[] pixels;
            if (raw.length <= MAX_SOURCE) pixels = decodeOrCached(raw, path);
            else pixels = fromImage(ImageIO.read(new SequenceInputStream(new ByteArrayInputStream(raw), in)));
            ColorMap map = new ColorMap();
            System.arraycopy(pixels, 0, map.buffer, 0, map.buffer.length);
            return map;
        } catch (IOException failure) {
            throw new RuntimeException("Loading colormap '" + path + "'", failure);
        }
    }

    private static Path gameDirOrNull() {
        try {
            return FabricLoader.getInstance().getGameDir();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int[] decodeOrCached(byte[] raw, String path) {
        Key key = new Key(raw);
        int[] cached = CACHE.get(key);
        if (cached != null) return cached;
        // Fast exact native STB decode for standard 1x1, 16x16, 256x1, 256x256 PNGs (~0.1 ms).
        int[] fast = tryFastPng(raw);
        if (fast != null) {
            CACHE.putIfAbsent(key, fast);
            return fast;
        }
        // Check preloaded content-addressed bundle (menu-30.bin) for all non-STB colormaps.
        Path gameDir = gameDirOrNull();
        ensureBundleLoaded(gameDir);
        cached = CACHE.get(key);
        if (cached != null) return cached;
        int[] pixels = decodePixels(raw, path);
        if (pixels != null) {
            CACHE.putIfAbsent(key, pixels);
            boolean added;
            synchronized (BUNDLE) {
                added = BUNDLE.size() < MAX_BUNDLE_ENTRIES && BUNDLE.putIfAbsent(key, pixels) == null;
            }
            if (added) scheduleBundleFlush(gameDir);
        }
        return pixels;
    }

    // Package-private test hook for bundle round-trip verification.
    public static void resetForTest() {
        CACHE.clear();
        BUNDLE.clear();
        bundleLoaded = false;
        bundleDir = null;
        FLUSH_PENDING.set(false);
    }

    public static int[] decodeWithDirForTest(Path gameDir, byte[] raw, String path) {
        Key key = new Key(raw);
        int[] cached = CACHE.get(key);
        if (cached != null) return cached;
        if (!bundleLoaded) preloadBundle(gameDir);
        cached = CACHE.get(key);
        if (cached != null) return cached;
        int[] pixels = decodePixels(raw, path);
        synchronized (BUNDLE) {
            BUNDLE.putIfAbsent(key, pixels);
        }
        CACHE.putIfAbsent(key, pixels);
        writeBundle(gameDir.resolve(".bta-optimisations"));
        return pixels;
    }

    private static int[] tryFastPng(byte[] raw) {
        PngDecoder.Image fast = PngDecoder.decode(raw);
        if (fast == null) return null;
        int w = fast.width(), h = fast.height();
        int[] src = fast.argb();
        if (w == 1 && h == 1) {
            int[] buf = new int[65536];
            Arrays.fill(buf, src[0]);
            return buf;
        }
        if (w == 256 && h == 256) {
            return src;
        }
        // Verified bit-exact to Java2D TYPE_INT_RGB Graphics.drawImage(img, 0, 0, 256, 256, null)
        // for all integer upscales dividing 256 (e.g. 16x16, 256x1).
        if (w > 0 && h > 0 && w <= 256 && h <= 256 && (256 % w) == 0 && (256 % h) == 0) {
            int[] buf = new int[65536];
            int sxScale = 256 / w, syScale = 256 / h;
            for (int sy = 0; sy < h; sy++) {
                int sRow = sy * w;
                int dRow0 = (sy * syScale) << 8;
                for (int sx = 0; sx < w; sx++) {
                    int rgb = 0xFF000000 | (src[sRow + sx] & 0xFFFFFF);
                    int dx0 = dRow0 + sx * sxScale;
                    Arrays.fill(buf, dx0, dx0 + sxScale, rgb);
                }
                for (int ry = 1; ry < syScale; ry++) {
                    System.arraycopy(buf, dRow0, buf, dRow0 + (ry << 8), 256);
                }
            }
            return buf;
        }
        return null;
    }

    public static int[] decodePixels(byte[] raw, String path) {
        int[] fast = tryFastPng(raw);
        if (fast != null) return fast;
        BufferedImage image;
        try {
            image = ImageIO.read(new ByteArrayInputStream(raw));
        } catch (Exception e) {
            throw new RuntimeException("Loading colormap: '" + path + "'", e);
        }
        if (image == null) throw new RuntimeException("Loading colormap: '" + path + "'");
        return fromImage(image);
    }

    private static int[] fromImage(BufferedImage image) {
        int[] buf = new int[65536];
        if (image.getWidth() == 1 && image.getHeight() == 1) {
            Arrays.fill(buf, image.getRGB(0, 0));
            return buf;
        }
        if (image.getWidth() != 256 || image.getHeight() != 256) {
            BufferedImage fixed = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
            Graphics g = fixed.getGraphics();
            g.drawImage(image, 0, 0, 256, 256, null);
            g.dispose();
            image = fixed;
        }
        image.getRGB(0, 0, 256, 256, buf, 0, 256);
        return buf;
    }
}
