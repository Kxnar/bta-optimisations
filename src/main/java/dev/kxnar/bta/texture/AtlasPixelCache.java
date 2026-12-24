package dev.kxnar.bta.texture;

import dev.kxnar.bta.cache.CacheFile;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.CRC32C;
import javax.imageio.ImageIO;

/** Content-addressed ARGB for the two private atlas passes. Never stores paths or missing images. */
public final class AtlasPixelCache {
    private static final int MAGIC = 0x42544101;
    private static final int MAX_BYTES = 16 << 20, MAX_IMAGES = 8192, MAX_SOURCE = 128 << 10;
    private static final int MAX_PIXELS = 256 * 1024;
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private static final ThreadLocal<AtlasPixelCache> ACTIVE = new ThreadLocal<>();
    private static final byte[] RUNTIME = (System.getProperty("java.runtime.version") + "/"
                    + System.getProperty("java.vendor"))
            .getBytes(StandardCharsets.UTF_8);
    private static final byte[] PNG = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};

    public interface Decoder {
        BufferedImage read(InputStream stream) throws IOException;
    }

    private record Source(byte[] bytes) {
        public int hashCode() {
            return Arrays.hashCode(bytes);
        }

        public boolean equals(Object other) {
            return other instanceof Source s && Arrays.equals(bytes, s.bytes);
        }
    }

    private record Pixels(int width, int height, int[] values) {
        BufferedImage image() {
            BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            int[] dst = ((DataBufferInt) out.getRaster().getDataBuffer()).getData();
            System.arraycopy(values, 0, dst, 0, values.length);
            return out;
        }

        boolean matches(BufferedImage image) {
            return image != null
                    && image.getWidth() == width
                    && image.getHeight() == height
                    && Arrays.equals(values, image.getRGB(0, 0, width, height, null, 0, width));
        }
    }

    private final Map<Source, Pixels> loaded = new HashMap<>(), used = new LinkedHashMap<>();
    private final Map<String, Pixels> sessionPaths = new HashMap<>(1536);
    private final Path directory;
    private int bytes, decoded, memoryHits, diskHits;
    private boolean changed;

    public AtlasPixelCache(Path game) {
        directory = game.resolve(".bta-optimisations");
        try {
            load();
        } catch (IOException | RuntimeException invalid) {
            loaded.clear();
        }
    }

    public static boolean supported() {
        var readers = ImageIO.getImageReadersByFormatName("PNG");
        if (!readers.hasNext()) return false;
        var first = readers.next();
        try {
            return first.getClass().getName().equals("com.sun.imageio.plugins.png.PNGImageReader")
                    && first.getClass().getClassLoader() == null
                    && !readers.hasNext();
        } finally {
            first.dispose();
        }
    }

    public void during(Runnable pass) {
        var previous = ACTIVE.get();
        ACTIVE.set(this);
        try {
            pass.run();
        } finally {
            if (previous == null) ACTIVE.remove();
            else ACTIVE.set(previous);
        }
    }

    public static BufferedImage readPath(String path, InputStream stream, Decoder original) throws IOException {
        var cache = ACTIVE.get();
        if (cache == null || stream == null || stream.getClass().getClassLoader() != null) return original.read(stream);
        if (path != null && !AUDIT) {
            Pixels hit = cache.sessionPaths.get(path);
            if (hit != null) {
                stream.close();
                return hit.image();
            }
        }
        return cache.decode(stream, original, PngDecoder.defaultPack(), path);
    }

    public static boolean hasSessionImage(String path) {
        var cache = ACTIVE.get();
        return cache != null && cache.sessionPaths.containsKey(path);
    }

    public static BufferedImage getSessionImage(String path) {
        if (path == null) return null;
        var cache = ACTIVE.get();
        if (cache == null) return null;
        Pixels hit = cache.sessionPaths.get(path);
        return hit != null ? hit.image() : null;
    }

    public static BufferedImage read(InputStream stream, Decoder original) throws IOException {
        var cache = ACTIVE.get();
        // Only local JDK streams. Custom mod streams may observe reads or return partial data.
        if (cache == null || stream == null || stream.getClass().getClassLoader() != null) return original.read(stream);
        return cache.decode(stream, original, PngDecoder.defaultPack(), null);
    }

    public BufferedImage decode(InputStream stream, Decoder original) throws IOException {
        return decode(stream, original, false, null);
    }

    BufferedImage decode(InputStream stream, Decoder original, boolean fastPng, String path) throws IOException {
        // Retain the prefix for oversized input and failures. Only the original decoder
        // consumes the stream on those paths and owns its usual close operation.
        int expected;
        try {
            expected = stream.available();
        } catch (IOException unavailable) {
            return original.read(stream);
        }
        if (expected > MAX_SOURCE) return original.read(stream);
        var input = new BufferedInputStream(stream, Math.max(512, expected + 1));
        input.mark(MAX_SOURCE + 1);
        byte[] raw;
        try {
            // Jar streams normally give the uncompressed length. Treat it as a hint only.
            raw = new byte[expected];
            if (input.readNBytes(raw, 0, raw.length) != expected || input.read() != -1) {
                input.reset();
                raw = input.readNBytes(MAX_SOURCE + 1);
            }
        } catch (IOException failure) {
            input.reset();
            return original.read(input);
        }
        input.reset();
        if (raw.length > MAX_SOURCE || raw.length < PNG.length || !Arrays.equals(raw, 0, 8, PNG, 0, 8))
            return original.read(input);
        Source key = new Source(raw);
        Pixels known = used.get(key);
        if (known != null) memoryHits++;
        else if ((known = loaded.get(key)) != null) {
            diskHits++;
            remember(key, known);
        }
        if (known != null) {
            if (path != null) sessionPaths.put(path, known);
            if (AUDIT) {
                if (!known.matches(original.read(input))) throw new AssertionError("cached atlas pixel drift");
            } else input.close();
            return known.image();
        }
        PngDecoder.Image fast = fastPng ? PngDecoder.decode(raw) : null;
        if (fast != null && (long) fast.width() * fast.height() <= MAX_PIXELS) {
            Pixels data = new Pixels(fast.width(), fast.height(), fast.argb());
            if (AUDIT) {
                if (!data.matches(original.read(input))) throw new AssertionError("fast atlas pixel drift");
            } else input.close();
            if (remember(key, data)) {
                changed = true;
                decoded++;
            }
            if (path != null) sessionPaths.put(path, data);
            return data.image();
        }
        var image = original.read(input);
        if (image != null
                && image.getClass() == BufferedImage.class
                && (long) image.getWidth() * image.getHeight() <= MAX_PIXELS) {
            int w = image.getWidth(), h = image.getHeight();
            Pixels data = new Pixels(w, h, image.getRGB(0, 0, w, h, null, 0, w));
            if (remember(key, data)) {
                changed = true;
                decoded++;
            }
            if (path != null) sessionPaths.put(path, data);
        }
        return image;
    }

    private boolean remember(Source key, Pixels data) {
        int cost = key.bytes.length + data.values.length * 4 + 12;
        if (used.size() == MAX_IMAGES || bytes + cost > MAX_BYTES - 512) return false;
        bytes += cost;
        used.put(key, data);
        return true;
    }

    private Path file() {
        return directory.resolve("atlas-v1.bin");
    }

    private static int crc(byte[] data, int n) {
        CRC32C crc = new CRC32C();
        crc.update(data, 0, n);
        return (int) crc.getValue();
    }

    private void load() throws IOException {
        if (Files.isSymbolicLink(directory) || !Files.isRegularFile(file(), LinkOption.NOFOLLOW_LINKS)) return;
        long fileSize = Files.size(file());
        if (fileSize < 16 + RUNTIME.length || fileSize > MAX_BYTES) return;
        byte[] raw = new byte[(int) fileSize];
        try (var in = Files.newInputStream(file(), LinkOption.NOFOLLOW_LINKS)) {
            if (in.readNBytes(raw, 0, raw.length) != raw.length || in.read() != -1) return;
        }
        int n = raw.length - 4;
        var in = ByteBuffer.wrap(raw);
        if (crc(raw, n) != in.getInt(n) || in.getInt() != MAGIC || in.getInt() != RUNTIME.length) return;
        for (byte b : RUNTIME) if (in.get() != b) return;
        int count = in.getInt();
        if (count < 0 || count > MAX_IMAGES) return;
        for (int i = 0; i < count; i++) {
            int size = in.getInt(), w = in.getInt(), h = in.getInt();
            long length = (long) w * h;
            if (size < 8
                    || size > MAX_SOURCE
                    || w <= 0
                    || h <= 0
                    || length > MAX_PIXELS
                    || size + length * 4 > in.remaining() - 4) throw new IOException("invalid image size");
            byte[] source = new byte[size];
            in.get(source);
            int[] pixels = new int[(int) length];
            in.asIntBuffer().get(pixels);
            in.position(in.position() + pixels.length * 4);
            if (loaded.put(new Source(source), new Pixels(w, h, pixels)) != null)
                throw new IOException("duplicate source");
        }
        if (in.remaining() != 4) throw new IOException("extra bytes");
    }

    public void finishAsync(boolean success) {
        sessionPaths.clear();
        if (AUDIT) System.out.println("AUDIT atlas decoded=" + decoded + " disk=" + diskHits + " memory=" + memoryHits);
        if (!success || !changed && used.size() == loaded.size()) return;
        byte[] payload = encodeCache();
        if (payload == null) return;
        CacheFile.runAsync(() -> writePayload(payload));
    }

    public void finish(boolean success) {
        sessionPaths.clear();
        if (AUDIT) System.out.println("AUDIT atlas decoded=" + decoded + " disk=" + diskHits + " memory=" + memoryHits);
        if (!success || !changed && used.size() == loaded.size()) return;
        byte[] payload = encodeCache();
        if (payload != null) writePayload(payload);
    }

    private byte[] encodeCache() {
        if (bytes + RUNTIME.length + 16 > MAX_BYTES) return null;
        var buffer = ByteBuffer.allocate(bytes + RUNTIME.length + 16);
        buffer.putInt(MAGIC).putInt(RUNTIME.length).put(RUNTIME).putInt(used.size());
        for (var entry : used.entrySet()) {
            byte[] source = entry.getKey().bytes;
            var p = entry.getValue();
            buffer.putInt(source.length).putInt(p.width).putInt(p.height).put(source);
            buffer.asIntBuffer().put(p.values);
            buffer.position(buffer.position() + p.values.length * 4);
        }
        buffer.putInt(crc(buffer.array(), buffer.position()));
        return buffer.array();
    }

    private void writePayload(byte[] payload) {
        Path staging = null;
        try {
            if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(directory);
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(file())) return;
            staging = Files.createTempFile(directory, "atlas-", ".tmp");
            Files.write(staging, payload, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            Files.move(staging, file(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            staging = null;
        } catch (IOException | RuntimeException ignored) {
            // A read-only directory, a full disk or unsupported atomic move leaves the prior cache alone.
        } finally {
            if (staging != null)
                try {
                    Files.deleteIfExists(staging);
                } catch (IOException | SecurityException ignored) {
                }
        }
    }
}
