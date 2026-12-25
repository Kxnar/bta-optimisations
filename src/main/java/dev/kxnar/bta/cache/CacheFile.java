package dev.kxnar.bta.cache;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32C;

/** Direct-mapped disk slots. Collisions are misses. No object deserialization or path keys. */
public final class CacheFile {
    public static final class SourceKey {
        private final byte[] raw;
        private final int hash;

        public SourceKey(byte[] raw) {
            this.raw = raw;
            this.hash = Arrays.hashCode(raw);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object object) {
            return object instanceof SourceKey k && hash == k.hash && Arrays.equals(raw, k.raw);
        }
    }

    private static final int MAGIC = 0x42545001;
    private static final ThreadPoolExecutor ASYNC = new ThreadPoolExecutor(
            0,
            1,
            3,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(32),
            task -> {
                var t = new Thread(null, task, "BTA prepared cache", 0L, false);
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY);
                return t;
            },
            new ThreadPoolExecutor.AbortPolicy());
    private final byte[] key;
    private final Path directory, file;
    private final int limit;

    public CacheFile(Path game, boolean audio, String format, byte[] source) {
        this(game, audio ? "pcm-" : "menu-", 0, audio ? 8 : 24, audio ? (12 << 20) : (2 << 20), format, source);
    }

    public CacheFile(Path game, String prefix, int slotBase, int slotCount, int limit, String format, byte[] source) {
        this(game, prefix, slotBase, slotCount, limit, digestBytes(format, source));
    }

    private CacheFile(Path game, String prefix, int slotBase, int slotCount, int limit, byte[] key) {
        this.key = key;
        this.directory = game.resolve(".bta-optimisations");
        int rawSlot = ((key[0] & 0xFF) | ((key[1] & 0xFF) << 8));
        int slot = slotBase + Math.floorMod(rawSlot, slotCount);
        this.file = directory.resolve(prefix + slot + ".bin");
        this.limit = limit;
    }

    private static byte[] digestBytes(String format, byte[] source) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            hash.update((Runtime.version() + "/" + System.getProperty("java.vendor") + "/" + format + "\0")
                    .getBytes(StandardCharsets.UTF_8));
            return hash.digest(source);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    /** Hash an int[] directly into a content-addressed slot without copying the full pixel array. */
    public static CacheFile forInts(
            Path game, String prefix, int slotBase, int slotCount, int limit, String format, int[] ints, int count) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            hash.update((Runtime.version() + "/" + System.getProperty("java.vendor") + "/" + format + "\0")
                    .getBytes(StandardCharsets.UTF_8));
            byte[] buf = new byte[4096];
            for (int i = 0; i < count; ) {
                int n = Math.min(1024, count - i);
                for (int j = 0; j < n; j++) putInt(buf, j << 2, ints[i + j]);
                hash.update(buf, 0, n << 2);
                i += n;
            }
            return new CacheFile(game, prefix, slotBase, slotCount, limit, hash.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static void putInt(byte[] bytes, int off, int v) {
        bytes[off] = (byte) (v >>> 24);
        bytes[off + 1] = (byte) (v >>> 16);
        bytes[off + 2] = (byte) (v >>> 8);
        bytes[off + 3] = (byte) v;
    }

    private static int crc(byte[] bytes) {
        var crc = new CRC32C();
        crc.update(bytes, 0, bytes.length);
        return (int) crc.getValue();
    }

    public byte[] read() {
        try {
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
            try (var in = new DataInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS))) {
                if (in.readInt() != MAGIC || !Arrays.equals(key, in.readNBytes(key.length))) return null;
                int length = in.readInt(), checksum = in.readInt();
                if (length <= 0 || length > limit) return null;
                byte[] bytes = new byte[length];
                in.readFully(bytes);
                return in.read() == -1 && crc(bytes) == checksum ? bytes : null;
            }
        } catch (IOException | SecurityException ignored) {
            return null;
        }
    }

    public byte[] keyCopy() {
        return key.clone();
    }

    public static boolean runAsync(Runnable task) {
        try {
            ASYNC.execute(task);
            return true;
        } catch (RejectedExecutionException ignored) {
            return false;
        }
    }

    public void writeAsync(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > limit) return;
        runAsync(() -> write(bytes));
    }

    public void write(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > limit) return;
        Path temp = null;
        try {
            if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(directory);
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(file)) return;
            temp = Files.createTempFile(directory, "prepared-", ".tmp");
            try (var out = new DataOutputStream(
                    Files.newOutputStream(temp, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS))) {
                out.writeInt(MAGIC);
                out.write(key);
                out.writeInt(bytes.length);
                out.writeInt(crc(bytes));
                out.write(bytes);
            }
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            temp = null;
        } catch (IOException | SecurityException ignored) {
            // Optional. Always keep the live decode on a read-only or full volume.
        } finally {
            if (temp != null)
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException | SecurityException ignored) {
                }
        }
    }
}
