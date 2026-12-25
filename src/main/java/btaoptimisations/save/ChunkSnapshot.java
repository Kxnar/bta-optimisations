package btaoptimisations.save;

import btaoptimisations.threads.HelperThread;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import net.minecraft.core.world.save.LevelData;
import net.minecraft.core.world.save.LevelStorage;
import net.minecraft.core.world.save.mcregion.RegionFileCache;

/**
 * The bytes of one chunk of a world that is being closed, on their way to its region file.
 *
 * <p>{@code BackgroundSaveMixin} has BTA's save thread write the chunk into this stream instead of the file. After that
 * nobody needs the chunk any more. Two threads compress the bytes, and {@link BackgroundWrites} puts them in the file.
 */
public final class ChunkSnapshot extends OutputStream implements BackgroundWrites.Write {
    /** A region file, which can write a chunk that is compressed already. */
    public interface Region {
        void btaopt$write(int x, int z, byte[] compressed);
    }

    /** Larger chunks go directly to their file. */
    private static final int MAX_LENGTH = 256 * 1024;

    private static final ThreadPoolExecutor COMPRESSORS = HelperThread.createPool("BTA chunk compression", 2);

    private static final ThreadLocal<byte[]> BUFFER = ThreadLocal.withInitial(() -> new byte[MAX_LENGTH]);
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
    /** The file itself if the chunk is too large, or else null. */
    private DataOutputStream file;

    private boolean isClosed, isComplete, isInFile;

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
        return isComplete;
    }

    void open(File directory, int x, int z) {
        if (this.directory != null || this.x != x || this.z != z)
            throw new IllegalStateException("A chunk is saved while another one is");
        this.directory = directory;
    }

    @Override
    public void write(int b) throws IOException {
        if (file == null && count == MAX_LENGTH) switchToFile();
        if (file != null) file.write(b);
        else buffer[count++] = (byte) b;
    }

    @Override
    public void write(byte[] bytes, int offset, int length) throws IOException {
        if (length <= 0) return;
        if (file == null && length > MAX_LENGTH - count) switchToFile();
        if (file != null) file.write(bytes, offset, length);
        else {
            System.arraycopy(bytes, offset, buffer, count, length);
            count += length;
        }
    }

    private void switchToFile() throws IOException {
        // The chunks before this one have to be in their files first.
        WorldCloser.await();
        storage.checkSessionLock();
        file = RegionFileCache.getChunkOutputStream(directory, x, z);
        if (count > 0) file.write(buffer, 0, count);
        buffer = null;
        count = 0;
    }

    @Override
    public void close() throws IOException {
        if (file != null) putInFile(file::close);
        else if (!isClosed) {
            content = Arrays.copyOf(buffer, count);
            buffer = null;
        }
        isClosed = true;
    }

    /** BTA has written the whole chunk, and would now add the difference in size to that of the world. */
    void finish(LevelData level) {
        if (!isClosed || isComplete) throw new IllegalStateException("The chunk is not written yet");
        this.level = level;
        if (file != null) addToSizeOfWorld();
        else {
            try {
                compressed = CompletableFuture.supplyAsync(this::compress, COMPRESSORS);
            } catch (RejectedExecutionException shuttingDown) {
                // Then run() compresses it.
            }
            WorldCloser.WRITES.submit(this);
        }
        isComplete = true;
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
            // A file has 32x32 chunks, and the lowest five bits say where in it a chunk is.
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
        if (!isInFile) throw new IOException("Could not write the chunk at " + x + ", " + z + " of " + directory);
    }

    /**
     * To be called when a region file has set the time of a chunk. That is the last thing it does, and the only sign that all
     * went well: it catches its own exceptions, and silently ignores a chunk that is too large.
     */
    public static void wroteTimestamp(int x, int z) {
        var chunk = WRITING.get();
        if (chunk != null && (chunk.x & 31) == x && (chunk.z & 31) == z) chunk.isInFile = true;
    }

    private void addToSizeOfWorld() {
        level.setSizeOnDisk(level.getSizeOnDisk() + RegionFileCache.getSizeDelta(directory, x, z));
    }
}
