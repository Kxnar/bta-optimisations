package dev.kxnar.bta.save;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One immutable serialized chunk at a time. Only the caller can publish a region buffer. */
public final class CompressedChunkPage extends OutputStream {
    private static final ThreadPoolExecutor WORKERS =
            new ThreadPoolExecutor(0, 2, 5, TimeUnit.SECONDS, new SynchronousQueue<>(), job -> {
                Thread worker = new Thread(null, job, "BTA close compression", 0L, false);
                worker.setDaemon(true);
                return worker;
            });
    private final RegionOutput output;
    private final byte[] data;
    private CompletableFuture<Void> job;
    private int n;
    private boolean streaming, closed, released;

    public CompressedChunkPage(RegionOutput output, byte[] data) {
        this.output = output;
        this.data = data;
    }

    private void reserve(int size) throws IOException {
        if (closed || released) throw new IOException("Closed region page");
        if (!streaming && size > data.length - n) {
            output.write(data, 0, n);
            streaming = true;
        }
    }

    @Override
    public void write(int b) throws IOException {
        reserve(1);
        if (streaming) output.write(b);
        else data[n++] = (byte) b;
    }

    @Override
    public void write(byte[] source, int start, int count) throws IOException {
        Objects.checkFromIndexSize(start, count, source.length);
        reserve(count);
        if (streaming) output.write(source, start, count);
        else {
            System.arraycopy(source, start, data, n, count);
            n += count;
        }
    }

    // The data stream is private to saveChunk and is never externally flushed.
    @Override
    public void close() throws IOException {
        if (closed || released) return;
        closed = true;
        if (!streaming) {
            try {
                job = CompletableFuture.runAsync(this::compress, WORKERS);
                return;
            } catch (RejectedExecutionException busy) {
                output.write(data, 0, n);
            }
        }
        output.finish();
    }

    private void compress() {
        try {
            output.write(data, 0, n);
            output.finish();
        } catch (IOException e) {
            throw new CompletionException(e);
        }
    }

    public void complete(boolean publish) throws IOException {
        if (released) throw new IOException("Page released twice");
        released = true;
        try {
            if (job != null) job.join();
            if (publish) {
                if (!closed) throw new IOException("Incomplete region data");
                output.close();
            }
        } catch (CompletionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Error error) throw error;
            if (cause instanceof IOException io) throw io;
            throw new IOException("Chunk compression failed", cause);
        } finally {
            output.abort();
        }
    }
}
