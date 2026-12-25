package dev.kxnar.bta.save;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.world.save.LevelData;
import net.minecraft.core.world.save.LevelStorage;
import net.minecraft.core.world.save.mcregion.RegionFileCache;

/**
 * One chunk of a world that is being closed, as the bytes that belong in its region file.
 *
 * <p>BTA's save thread writes the chunk into this stream instead of into the file ({@code BackgroundSaveMixin}
 * sees to that). Once it has, the chunk itself is not needed any more: two threads compress the bytes, and
 * {@link BackgroundWrites} puts them in the file.
 */
public final class ChunkSnapshot extends OutputStream implements BackgroundWrites.Write {
    /** A region file, which can write a chunk that is compressed already. */
    public interface Region {
        void btaopt$write(int x, int z, byte[] compressed);
    }

    /** A chunk with more than this goes directly to its file. */
    private static final int LARGEST = 256 * 1024;

    private static final ThreadPoolExecutor COMPRESSORS =
            new ThreadPoolExecutor(2, 2, 3, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), task -> {
                var thread = new Thread(null, task, "BTA final deflate", 0L, false);
                thread.setDaemon(true);
                return thread;
            });

    static {
        COMPRESSORS.allowCoreThreadTimeOut(true);
    }

    private static final ThreadLocal<byte[]> BUFFER = ThreadLocal.withInitial(() -> new byte[LARGEST]);
    /** The one that this thread is filling. */
    private static final ThreadLocal<ChunkSnapshot> FILLING = new ThreadLocal<>();
    /** The one that this thread is putting in a file. */
    private static final ThreadLocal<ChunkSnapshot> WRITING = new ThreadLocal<>();

    private final LevelStorage storage;
    final int x, z;
    private File directory;
    private LevelData level;

    private byte[] buffer = BUFFER.get();
    private int count;
    /** The final content, once the stream is closed. */
    private byte[] content;

    private CompletableFuture<byte[]> compressed;
    /** Set if the chunk was too large, so that everything goes to the file at once. */
    private DataOutputStream direct;

    private boolean closed, complete, inFile;

    ChunkSnapshot(LevelStorage storage, int x, int z) {
        this.storage = storage;
        this.x = x;
        this.z = z;
    }

    // ---- Filling it, on BTA's save thread.

    static ChunkSnapshot filling() {
        return FILLING.get();
    }

    void beginFilling() {
        FILLING.set(this);
    }

    void endFilling() {
        FILLING.remove();
    }

    /** Whether BTA got to the end of saving the chunk. It logs exceptions and goes on. */
    boolean isComplete() {
        return complete;
    }

    void open(File directory, int x, int z) {
        if (this.directory != null || this.x != x || this.z != z)
            throw new IllegalStateException("A chunk is saved while another one is");
        this.directory = directory;
    }

    @Override
    public void write(int b) throws IOException {
        if (direct == null && count == LARGEST) switchToFile();
        if (direct != null) direct.write(b);
        else buffer[count++] = (byte) b;
    }

    @Override
    public void write(byte[] bytes, int offset, int length) throws IOException {
        if (length <= 0) return;
        if (direct == null && length > LARGEST - count) switchToFile();
        if (direct != null) direct.write(bytes, offset, length);
        else {
            System.arraycopy(bytes, offset, buffer, count, length);
            count += length;
        }
    }

    /** Too large to keep. The chunks before it have to be written first. */
    private void switchToFile() throws IOException {
        WorldCloser.await();
        storage.checkSessionLock();
        direct = RegionFileCache.getChunkOutputStream(directory, x, z);
        if (count > 0) direct.write(buffer, 0, count);
        buffer = null;
        count = 0;
    }

    @Override
    public void close() throws IOException {
        if (direct != null) putInFile(direct::close);
        else if (!closed) {
            content = Arrays.copyOf(buffer, count);
            buffer = null;
        }
        closed = true;
    }

    /** BTA has written the whole chunk, and would now add the difference in size to that of the world. */
    void finish(LevelData level) {
        if (!closed || complete) throw new IllegalStateException("The chunk is not written yet");
        this.level = level;
        if (direct != null) addToSizeOfWorld();
        else {
            try {
                compressed = CompletableFuture.supplyAsync(this::compress, COMPRESSORS);
            } catch (RejectedExecutionException shuttingDown) {
                // Whoever writes it compresses it too.
            }
            WorldCloser.WRITES.submit(this);
        }
        complete = true;
    }

    private byte[] compress() {
        var result = new ByteArrayOutputStream(8192);
        try (var out = new RegionOutput(result)) {
            out.write(content, 0, content.length);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return result.toByteArray();
    }

    // ---- Putting it in the file.

    @Override
    public void run() throws IOException {
        byte[] bytes = compressed == null ? compress() : compressed.join();
        storage.checkSessionLock();
        synchronized (RegionFileCache.class) {
            var region = (Region) RegionFileCache.loadRegionFileFromCoords(directory, x, z);
            putInFile(() -> region.btaopt$write(x & 31, z & 31, bytes));
            addToSizeOfWorld();
        }
    }

    private interface FileWrite {
        void run() throws IOException;
    }

    private void putInFile(FileWrite write) throws IOException {
        WRITING.set(this);
        try {
            write.run();
        } finally {
            WRITING.remove();
        }
        if (!inFile) throw new IOException("Could not write the chunk at " + x + ", " + z + " of " + directory);
    }

    /**
     * A region file has set the time of a chunk, the last thing it does. It catches exceptions and ignores
     * a chunk that is too large, so this is the only sign that all went well.
     */
    public static void wroteTimestamp(int x, int z) {
        var chunk = WRITING.get();
        if (chunk != null && (chunk.x & 31) == x && (chunk.z & 31) == z) chunk.inFile = true;
    }

    private void addToSizeOfWorld() {
        level.setSizeOnDisk(level.getSizeOnDisk() + RegionFileCache.getSizeDelta(directory, x, z));
    }
}
