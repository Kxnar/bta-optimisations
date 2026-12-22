package dev.kxnar.bta;

import java.io.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.*;

/** Bulk decode private zlib sectors for the one-shot chunk reader only. */
public final class RegionInput extends InflaterInputStream {
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private static final AtomicBoolean REPORTED = new AtomicBoolean();
    private static final ThreadLocal<Scratch> SPARE = new ThreadLocal<>();
    private static final class Scratch {
        final byte[] page = new byte[8192], plain = new byte[256 * 1024];
    }
    private Scratch lease;

    public RegionInput(InputStream in) { super(in); }

    // The caller owns this stream from construction through the end of NbtIo.read.
    // Unrelated RegionFile consumers retain the exact InflaterInputStream API.
    public static final class Source extends DataInputStream {
        public Source(InputStream in) { super(in); }
        public com.mojang.nbt.tags.CompoundTag readTag() throws IOException {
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
        if (in.getClass() != ByteArrayInputStream.class || inf.getBytesRead() != 0 || lease != null)
            return null;
        Scratch scratch = SPARE.get();
        if (scratch == null) scratch = new Scratch();
        else SPARE.remove();
        // Read only our private sector. Do not deliver a single byte before validation.
        // Reset on a bad trailer too, since stock may finish the NBT before reaching it.
        in.mark(0);
        try {
            int size = 0;
            while (!inf.finished()) {
                if (size == scratch.plain.length || inf.needsDictionary()) return null;
                if (inf.needsInput()) {
                    int count = in.read(scratch.page);
                    if (count <= 0) return null;
                    inf.setInput(scratch.page, 0, count);
                }
                int n = inf.inflate(scratch.plain, size, scratch.plain.length - size);
                if (n == 0 && !inf.finished() && !inf.needsInput()) return null;
                size += n;
            }
            if (AUDIT && REPORTED.compareAndSet(false, true))
                System.out.println("AUDIT bulk region decode verified");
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

    @Override public void close() throws IOException {
        super.close();
        if (lease != null && SPARE.get() == null) SPARE.set(lease);
        lease = null;
    }
}
