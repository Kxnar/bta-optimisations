package btaoptimisations.cache;

import btaoptimisations.threads.HelperThread;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32C;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Keeps results that take long to compute for the next session, in the folder {@code .bta-optimisations} of the game.
 *
 * <p>There is a fixed number of files for each kind of result. A hash of everything that the result was made from picks the
 * file, and is also stored in it. So an outdated result is never used, and two results that need the same file replace each
 * other. Users may delete the folder at any time. If anything is wrong with a file, {@link #read} returns null.
 */
public final class CacheFile {
    public enum Kind {
        // Start of the file name, how many files, and how large each may be.
        ATLAS("atlas-", 1, 16 << 20),
        MIPMAPS("mipmaps-", 6, 12 << 20),
        COLOURS("colours-", 64, 256 << 10),
        SOUND("pcm-", 8, 12 << 20),
        SHADER("stage-", 256, 256 << 10),
        PIPELINES("pipelines-", 1, 64 << 10);

        private final String name;
        private final int files, maxBytes;

        Kind(String name, int files, int maxBytes) {
            this.name = name;
            this.files = files;
            this.maxBytes = maxBytes;
        }
    }

    private static final String FOLDER = ".bta-optimisations";
    /** The first four bytes of each file. */
    private static final int MAGIC = 0x42545001;

    /** Writes the files one after the other. If too many are waiting, the next ones are not written at all. */
    private static final ThreadPoolExecutor WRITER = new ThreadPoolExecutor(
            0,
            1,
            3,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(32),
            HelperThread.factory("BTA cache files"),
            new ThreadPoolExecutor.DiscardPolicy());

    private final Path file;
    private final int maxBytes;
    private final byte[] key;

    /**
     * @param format any name for how the result is computed and stored. Change it whenever you change that
     * @param source everything that the result depends on
     */
    public CacheFile(Kind kind, String format, byte[] source) {
        this(FabricLoader.getInstance().getGameDir(), kind, format, source);
    }

    public CacheFile(Path game, Kind kind, String format, byte[] source) {
        this(game, kind, hash(format).digest(source));
    }

    public CacheFile(Path game, Kind kind, String format, int[] source) {
        this(game, kind, hash(format, source));
    }

    private CacheFile(Path game, Kind kind, byte[] key) {
        this.key = key;
        maxBytes = kind.maxBytes;
        int number = Math.floorMod(key[0] & 0xFF | (key[1] & 0xFF) << 8, kind.files);
        file = game.resolve(FOLDER).resolve(kind.name + number + ".bin");
    }

    /** Includes the version of Java, because Java decodes images and sounds for us. */
    private static MessageDigest hash(String format) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            String all = Runtime.version() + "/" + System.getProperty("java.vendor") + "/" + format + "\0";
            hash.update(all.getBytes(StandardCharsets.UTF_8));
            return hash;
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static byte[] hash(String format, int[] source) {
        var hash = hash(format);
        var part = ByteBuffer.allocate(4096);
        for (int start = 0; start < source.length; start += 1024) {
            int count = Math.min(1024, source.length - start);
            part.asIntBuffer().put(source, start, count);
            hash.update(part.array(), 0, count * 4);
        }
        return hash.digest();
    }

    byte[] key() {
        return key.clone();
    }

    /** Returns what was written for the same source, or null. */
    public byte[] read() {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        try (var in = new DataInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS))) {
            if (in.readInt() != MAGIC || !Arrays.equals(key, in.readNBytes(key.length))) return null;
            int length = in.readInt(), checksum = in.readInt();
            if (length <= 0 || length > maxBytes) return null;
            byte[] result = new byte[length];
            in.readFully(result);
            return in.read() == -1 && checksum(result) == checksum ? result : null;
        } catch (IOException | SecurityException unreadable) {
            return null;
        }
    }

    /** Writes the result in the background. The array must not change any more. */
    public void writeAsync(byte[] result) {
        WRITER.execute(() -> write(result));
    }

    public void write(byte[] result) {
        if (result.length == 0 || result.length > maxBytes || Files.isSymbolicLink(file)) return;
        Path unfinished = null;
        try {
            Files.createDirectories(file.getParent());
            // Under another name first, so that nobody ever reads half a file.
            unfinished = Files.createTempFile(file.getParent(), "unfinished-", ".tmp");
            try (var out = new DataOutputStream(Files.newOutputStream(unfinished, StandardOpenOption.WRITE))) {
                out.writeInt(MAGIC);
                out.write(key);
                out.writeInt(result.length);
                out.writeInt(checksum(result));
                out.write(result);
            }
            Files.move(unfinished, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | SecurityException e) {
            // The disk may be full or read-only. Then the result is computed again next time.
            if (unfinished != null) unfinished.toFile().delete();
        }
    }

    /** Waits until everything so far has been written. For tests. */
    public static void awaitWrites() {
        try {
            WRITER.submit(() -> {}).get();
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int checksum(byte[] bytes) {
        var crc = new CRC32C();
        crc.update(bytes, 0, bytes.length);
        return (int) crc.getValue();
    }

    /** Deletes what versions up to 0.2.0 left behind: up to 50 MB of menu backgrounds, and an atlas in an old format. */
    public static void removeOldFiles() {
        Path folder = FabricLoader.getInstance().getGameDir().resolve(FOLDER);
        WRITER.execute(() -> {
            try (var old = Files.newDirectoryStream(folder, "{menu-*,atlas-v1}.bin")) {
                for (Path file : old) Files.delete(file);
            } catch (IOException | RuntimeException e) {
                // Then they stay. They only take up space.
            }
        });
    }
}
