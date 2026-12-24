package dev.kxnar.bta.save;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/** Only a successfully finished stream may return its compressor to the pool.
 * Uses direct ByteBuffers with Deflater to avoid JNI GetPrimitiveArrayCritical (GCLocker). */
public final class RegionOutput extends DeflaterOutputStream {
    private static final int STAGE = 8192, OUT = 8192, MAX_POOL = 16;
    private static final ByteBuffer EMPTY = ByteBuffer.allocateDirect(0);
    private static final ConcurrentLinkedQueue<Scratch> POOL = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger POOLED = new AtomicInteger();
    private static final ThreadLocal<Deflater> SPARE = new ThreadLocal<>();

    private static final class Scratch {
        final ByteBuffer in = ByteBuffer.allocateDirect(STAGE);
        final ByteBuffer out = ByteBuffer.allocateDirect(OUT);
        final byte[] copy = new byte[OUT];
    }

    private static Scratch borrow() {
        Scratch s = POOL.poll();
        if (s != null) {
            POOLED.decrementAndGet();
            s.in.clear();
            s.out.clear();
            return s;
        }
        return new Scratch();
    }

    private static void giveBack(Scratch s) {
        if (s == null) return;
        if (POOLED.get() < MAX_POOL) {
            POOLED.incrementAndGet();
            POOL.offer(s);
        }
    }

    private static Deflater acquire() {
        Deflater compressor = SPARE.get();
        if (compressor == null) return new Deflater();
        SPARE.remove();
        compressor.reset();
        return compressor;
    }

    private Scratch scratch;
    private boolean finished, released;

    public RegionOutput(OutputStream output) {
        super(output, acquire(), 1);
        this.scratch = borrow();
    }

    private void ensureOpen() throws IOException {
        if (released || def == null) throw new IOException("Stream closed");
    }

    private void flushIn() throws IOException {
        ByteBuffer in = scratch.in;
        if (in.position() == 0) return;
        in.flip();
        def.setInput(in);
        drain();
        def.setInput(EMPTY);
        in.clear();
    }

    private void drain() throws IOException {
        ByteBuffer outBuf = scratch.out;
        byte[] copy = scratch.copy;
        while (!def.needsInput()) {
            outBuf.clear();
            int n = def.deflate(outBuf);
            if (n > 0) {
                outBuf.flip();
                outBuf.get(copy, 0, n);
                out.write(copy, 0, n);
            } else break;
        }
    }

    @Override
    public void write(int b) throws IOException {
        ensureOpen();
        if (def.finished()) throw new IOException("write beyond end of stream");
        if (!scratch.in.hasRemaining()) flushIn();
        scratch.in.put((byte) b);
    }

    @Override
    public void write(byte[] bytes, int off, int len) throws IOException {
        ensureOpen();
        if (def.finished()) throw new IOException("write beyond end of stream");
        Objects.checkFromIndexSize(off, len, bytes.length);
        if (len == 0) return;
        ByteBuffer in = scratch.in;
        int pos = off, rem = len;
        while (rem > 0) {
            int take = Math.min(rem, in.remaining());
            in.put(bytes, pos, take);
            pos += take;
            rem -= take;
            if (!in.hasRemaining()) flushIn();
        }
    }

    @Override
    public void finish() throws IOException {
        ensureOpen();
        if (finished) return;
        flushIn();
        if (!def.finished()) {
            def.finish();
            ByteBuffer outBuf = scratch.out;
            byte[] copy = scratch.copy;
            while (!def.finished()) {
                outBuf.clear();
                int n = def.deflate(outBuf);
                if (n > 0) {
                    outBuf.flip();
                    outBuf.get(copy, 0, n);
                    out.write(copy, 0, n);
                }
            }
        }
        finished = true;
    }

    @Override
    public void flush() throws IOException {
        ensureOpen();
        flushIn();
        out.flush();
    }

    /** Never close the backing region buffer after a failed page. Its close publishes. */
    void abort() {
        if (released) return;
        released = true;
        giveBack(scratch);
        scratch = null;
        def.end();
        def = null;
    }

    @Override
    public void close() throws IOException {
        if (released) return;
        released = true;
        boolean ok = false;
        try {
            if (!finished) {
                flushIn();
                if (!def.finished()) {
                    def.finish();
                    ByteBuffer outBuf = scratch.out;
                    byte[] copy = scratch.copy;
                    while (!def.finished()) {
                        outBuf.clear();
                        int n = def.deflate(outBuf);
                        if (n > 0) {
                            outBuf.flip();
                            outBuf.get(copy, 0, n);
                            out.write(copy, 0, n);
                        }
                    }
                }
                finished = true;
            }
            out.close();
            ok = true;
        } finally {
            giveBack(scratch);
            scratch = null;
            if (ok && SPARE.get() == null) SPARE.set(def);
            else def.end();
            // A caller retaining an already-closed stream must never reach a new lease.
            def = null;
        }
    }
}
