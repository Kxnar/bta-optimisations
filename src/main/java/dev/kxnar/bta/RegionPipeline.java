package dev.kxnar.bta;

import java.io.*;
import java.util.Objects;
import java.util.concurrent.*;

/**
 * Overlap serial NBT construction with compression. Lease exactly two 32 KiB pages
 * per stream and never let the worker reach a world, chunk or open region file.
 * The caller retains the final partial page, zlib finish and region publication.
 */
public final class RegionPipeline extends OutputStream {
    private static final int PAGE = 32768;
    private static final ThreadLocal<byte[][]> SPARE = new ThreadLocal<>();
    private static final ThreadPoolExecutor WORKER = new ThreadPoolExecutor(0, 1, 5, TimeUnit.SECONDS,
            new SynchronousQueue<>(), job -> {
                Thread thread = new Thread(null, job, "BTA region compression", 0L, false);
                thread.setDaemon(true);
                return thread;
            });

    private final RegionOutput stream;
    private byte[][] pages;
    private int current, fill;
    private CompletableFuture<Void> pending;
    private boolean failed;

    public RegionPipeline(RegionOutput stream) {
        this.stream = Objects.requireNonNull(stream);
        pages = SPARE.get();
        if (pages != null) SPARE.remove();
        else pages = new byte[2][PAGE];
    }

    private void open() throws IOException {
        if (pages == null || failed) throw new IOException("Region output unavailable");
    }

    private void join() throws IOException {
        if (pending == null) return;
        try {
            pending.join();
        } catch (CompletionException e) {
            failed = true;
            Throwable cause = e.getCause();
            if (cause instanceof IOException io) throw io;
            if (cause instanceof Error error) throw error;
            throw new IOException("Compressing a region page", cause);
        } finally {
            pending = null;
        }
    }

    private void send() throws IOException {
        join();
        byte[] complete = pages[current];
        RegionOutput sink = stream;
        try {
            pending = CompletableFuture.runAsync(() -> {
                try { sink.write(complete); }
                catch (IOException e) { throw new CompletionException(e); }
            }, WORKER);
        } catch (RejectedExecutionException busy) {
            writeNow(complete, PAGE);
        }
        fill = 0;
        current ^= 1;
    }

    private void writeNow(byte[] bytes, int count) throws IOException {
        boolean ok = false;
        try {
            stream.write(bytes, 0, count);
            ok = true;
        } finally {
            if (!ok) failed = true;
        }
    }

    @Override public void write(int value) throws IOException {
        open();
        pages[current][fill++] = (byte)value;
        if (fill == PAGE) send();
    }

    @Override public void write(byte[] data, int start, int length) throws IOException {
        Objects.checkFromIndexSize(start, length, data.length);
        open();
        while (length > 0) {
            int n = Math.min(length, PAGE - fill);
            System.arraycopy(data, start, pages[current], fill, n);
            start += n;
            length -= n;
            fill += n;
            if (fill == PAGE) send();
        }
    }

    @Override public void flush() throws IOException {
        open();
        join();
        if (fill > 0) writeNow(pages[current], fill);
        fill = 0;
        try { stream.flush(); }
        catch (IOException e) { failed = true; throw e; }
    }

    @Override public void close() throws IOException {
        if (pages == null) return;
        boolean published = false;
        try {
            flush();
            stream.close();
            published = true;
        } finally {
            if (!published) stream.abort();
            if (SPARE.get() == null) SPARE.set(pages);
            pages = null;
        }
    }
}
