package dev.kxnar.bta.save;

import com.mojang.nbt.tags.CompoundTag;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.DataFormatException;
import java.util.zip.InflaterInputStream;

/** Bulk decode private zlib sectors for the one-shot chunk reader only.
 * Uses direct ByteBuffers with Inflater to avoid JNI GetPrimitiveArrayCritical (GCLocker). */
public final class RegionInput extends InflaterInputStream {
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private static final AtomicBoolean REPORTED = new AtomicBoolean();
    private static final ThreadLocal<Scratch> SPARE = new ThreadLocal<>();

    private static final class Scratch {
        final byte[] page = new byte[8192], plain = new byte[256 * 1024];
        final ByteBuffer directIn = ByteBuffer.allocateDirect(8192);
        final ByteBuffer directOut = ByteBuffer.allocateDirect(256 * 1024);
    }

    private Scratch lease;

    public RegionInput(InputStream in) {
        super(in);
    }

    // The caller owns this stream from construction through the end of NbtIo.read.
    // Unrelated RegionFile consumers retain the exact InflaterInputStream API.
    public static final class Source extends DataInputStream {
        public Source(InputStream in) {
            super(in);
        }

        public CompoundTag readTag() throws IOException {
            return NbtScratch.read(chunk());
        }

        public DataInputStream chunk() throws IOException {
            if (in instanceof RegionInput compressed) {
                DataInputStream fast = compressed.unpack();
                if (fast != null) return fast;
            }
            return this;
        }
    }

    private DataInputStream unpack() throws IOException {
        if (in.getClass() != ByteArrayInputStream.class || inf.getBytesRead() != 0 || lease != null) return null;
        Scratch scratch = SPARE.get();
        if (scratch == null) scratch = new Scratch();
        else SPARE.remove();
        // Read only our private sector. Do not deliver a single byte before validation.
        // Reset on a bad trailer too, since stock may finish the NBT before reaching it.
        in.mark(0);
        try {
            ByteBuffer dIn = scratch.directIn;
            ByteBuffer dOut = scratch.directOut;
            dOut.clear();
            while (!inf.finished()) {
                if (!dOut.hasRemaining() || inf.needsDictionary()) return null;
                if (inf.needsInput()) {
                    int count = in.read(scratch.page);
                    if (count <= 0) return null;
                    dIn.clear();
                    dIn.put(scratch.page, 0, count).flip();
                    inf.setInput(dIn);
                }
                int n = inf.inflate(dOut);
                if (n == 0 && !inf.finished() && !inf.needsInput()) return null;
            }
            int size = dOut.position();
            dOut.flip();
            dOut.get(scratch.plain, 0, size);
            if (AUDIT && REPORTED.compareAndSet(false, true)) System.out.println("AUDIT bulk region decode verified");
            lease = scratch;
            return new DataInputStream(new ByteArrayInputStream(scratch.plain, 0, size));
        } catch (DataFormatException corrupt) {
            return null;
        } finally {
            if (lease == null) {
                inf.reset();
                in.reset();
                SPARE.set(scratch);
            }
        }
    }

    @Override
    public void close() throws IOException {
        super.close();
        if (lease != null && SPARE.get() == null) SPARE.set(lease);
        lease = null;
    }
}
