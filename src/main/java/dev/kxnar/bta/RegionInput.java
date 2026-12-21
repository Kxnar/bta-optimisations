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
        private RegionReadAhead.Page ready;
        boolean prepared() { return ready != null; }

        boolean accept(RegionReadAhead.Page page) {
            if (ready != null || !(in instanceof RegionInput current) || !current.matches(page)) return false;
            if (AUDIT) {
                try (var check = new InflaterInputStream(new ByteArrayInputStream(page.encoded,0,page.length))) {
                    byte[] serial = check.readAllBytes();
                    if (!java.util.Arrays.equals(serial,0,serial.length,page.plain,0,page.size))
                        throw new AssertionError("read-ahead bytes diverged");
                } catch (IOException e) { throw new AssertionError(e); }
            }
            page.leased = true;
            ready = page;
            return true;
        }

        @Override public void close() throws IOException {
            try { super.close(); }
            finally {
                if (ready != null) ready.leased = false;
                ready = null;
            }
        }

        public Source(InputStream in) { super(in); }
        public com.mojang.nbt.tags.CompoundTag readTag() throws IOException {
            if (ready!=null && ready.decoded!=null) {
                var tag=ready.decoded;
                ready.decoded=null;
                return tag;
            }
            return NbtScratch.read(chunk());
        }

        public DataInputStream chunk() throws IOException {
            if (ready != null && ready.plain!=null)
                return new DataInputStream(new ByteArrayInputStream(ready.plain,0,ready.size));
            if (in instanceof RegionInput compressed) {
                DataInputStream fast = compressed.unpack();
                if (fast != null) return fast;
            }
            return this;
        }
    }

    private boolean matches(RegionReadAhead.Page page) {
        if (!(in instanceof ByteArrayInputStream bytes) || bytes.getClass() != ByteArrayInputStream.class
                || inf.getBytesRead() != 0 || bytes.available() != page.length) return false;
        bytes.mark(0);
        try {
            for (int offset=0; offset<page.length;) {
                int n = bytes.read(buf,0,Math.min(buf.length,page.length-offset));
                if (n <= 0 || !java.util.Arrays.equals(buf,0,n,page.encoded,offset,offset+n)) return false;
                offset += n;
            }
            return true;
        } finally { bytes.reset(); }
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
