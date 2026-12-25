package btaoptimisations.save;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/**
 * Compresses a chunk for its region file. Gives the same bytes as a {@link DeflaterOutputStream}, but uses the compressor
 * and its buffers again for the next chunk.
 *
 * <p>The buffers are outside of the Java heap. While the compressor works on a Java array, the garbage collector may have to
 * wait for it, and the whole game waits for the garbage collector.
 */
public final class RegionOutput extends DeflaterOutputStream {
    private static final int BUFFER = 8192, MAX_SPARE_BUFFERS = 16;
    private static final ByteBuffer NOTHING = ByteBuffer.allocateDirect(0);

    private static final class Buffers {
        final ByteBuffer plain = ByteBuffer.allocateDirect(BUFFER);
        final ByteBuffer compressed = ByteBuffer.allocateDirect(BUFFER);
        /** For the stream below, which needs an array. */
        final byte[] array = new byte[BUFFER];
    }

    private static final ConcurrentLinkedQueue<Buffers> spareBuffers = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger spareBufferCount = new AtomicInteger();
    private static final ThreadLocal<Deflater> spareCompressor = new ThreadLocal<>();

    private Buffers buffers = takeBuffers();
    private boolean finished, closed;

    public RegionOutput(OutputStream output) {
        super(output, takeCompressor(), 1);
    }

    private static Buffers takeBuffers() {
        Buffers spare = spareBuffers.poll();
        if (spare == null) return new Buffers();
        spareBufferCount.decrementAndGet();
        spare.plain.clear();
        return spare;
    }

    private static void giveBack(Buffers buffers) {
        if (spareBufferCount.get() >= MAX_SPARE_BUFFERS) return;
        spareBufferCount.incrementAndGet();
        spareBuffers.offer(buffers);
    }

    private static Deflater takeCompressor() {
        Deflater spare = spareCompressor.get();
        if (spare == null) return new Deflater();
        spareCompressor.remove();
        spare.reset();
        return spare;
    }

    private void checkWritable() throws IOException {
        if (closed) throw new IOException("Stream closed");
        if (def.finished()) throw new IOException("write beyond end of stream");
    }

    @Override
    public void write(int b) throws IOException {
        checkWritable();
        if (!buffers.plain.hasRemaining()) compressBuffer();
        buffers.plain.put((byte) b);
    }

    @Override
    public void write(byte[] bytes, int offset, int length) throws IOException {
        checkWritable();
        Objects.checkFromIndexSize(offset, length, bytes.length);
        ByteBuffer plain = buffers.plain;
        while (length > 0) {
            int part = Math.min(length, plain.remaining());
            plain.put(bytes, offset, part);
            offset += part;
            length -= part;
            if (!plain.hasRemaining()) compressBuffer();
        }
    }

    private void compressBuffer() throws IOException {
        ByteBuffer plain = buffers.plain;
        if (plain.position() == 0) return;
        def.setInput(plain.flip());
        while (!def.needsInput() && writeCompressed() > 0) {}
        def.setInput(NOTHING);
        plain.clear();
    }

    /** Writes up to a buffer of compressed bytes. Returns how many. */
    private int writeCompressed() throws IOException {
        ByteBuffer compressed = buffers.compressed.clear();
        int count = def.deflate(compressed);
        if (count > 0) {
            compressed.flip().get(buffers.array, 0, count);
            out.write(buffers.array, 0, count);
        }
        return count;
    }

    @Override
    public void flush() throws IOException {
        if (closed) throw new IOException("Stream closed");
        compressBuffer();
        out.flush();
    }

    @Override
    public void finish() throws IOException {
        if (closed) throw new IOException("Stream closed");
        if (finished) return;
        compressBuffer();
        def.finish();
        while (!def.finished()) writeCompressed();
        finished = true;
    }

    @Override
    public void close() throws IOException {
        if (closed) return;
        boolean successful = false;
        try {
            finish();
            // This writes the chunk, so it must not happen after a failure.
            out.close();
            successful = true;
        } finally {
            closed = true;
            giveBack(buffers);
            buffers = null;
            if (successful && spareCompressor.get() == null) spareCompressor.set(def);
            else def.end();
            def = null; // It belongs to the next stream now.
        }
    }
}
