package dev.kxnar.bta;

import java.io.*;
import java.util.zip.*;

/** Only a successfully finished stream may return its compressor to the current thread. */
public final class RegionOutput extends DeflaterOutputStream {
    private static final ThreadLocal<Deflater> SPARE = new ThreadLocal<>();
    private boolean released;

    private static Deflater acquire() {
        Deflater compressor = SPARE.get();
        if (compressor == null) return new Deflater();
        SPARE.remove();
        compressor.reset();
        return compressor;
    }

    public RegionOutput(OutputStream output) {
        super(output, acquire());
    }

    /** Never close the backing region buffer after a failed page. Its close publishes. */
    void abort() {
        if (released) return;
        released = true;
        def.end();
        def = null;
    }

    @Override public void close() throws IOException {
        if (released) return;
        released = true;
        boolean finished = false;
        try {
            super.close();
            finished = true;
        } finally {
            if (finished && SPARE.get() == null) SPARE.set(def);
            else def.end();
            // A caller retaining an already-closed stream must never reach a new lease.
            def = null;
        }
    }
}
