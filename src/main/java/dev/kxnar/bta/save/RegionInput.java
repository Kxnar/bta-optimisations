package dev.kxnar.bta.save;

import com.mojang.nbt.tags.CompoundTag;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.zip.DataFormatException;
import java.util.zip.InflaterInputStream;

/**
 * Decompresses a chunk of a region file in one go. BTA reads it a few bytes at a time through several
 * streams.
 *
 * <p>If anything about the data is unusual, it starts over in Java's way, so that damaged chunks fail as
 * they do in BTA, and after as many bytes. The buffers are outside of the Java heap for the same reason as
 * in {@link RegionOutput}.
 */
public final class RegionInput extends InflaterInputStream {
    private static final int SECTOR = 8192, LARGEST = 256 * 1024;

    private static final class Buffers {
        final byte[] sector = new byte[SECTOR], content = new byte[LARGEST];
        final ByteBuffer directSector = ByteBuffer.allocateDirect(SECTOR);
        final ByteBuffer directContent = ByteBuffer.allocateDirect(LARGEST);
    }

    private static final ThreadLocal<Buffers> spare = new ThreadLocal<>();

    /** Set while somebody reads the content from them. */
    private Buffers buffers;

    public RegionInput(InputStream in) {
        super(in);
    }

    /** What BTA gets to read a chunk from. Only our own loader asks it for the content in one piece. */
    public static final class Source extends DataInputStream {
        public Source(InputStream in) {
            super(in);
        }

        public CompoundTag readTag() throws IOException {
            return NbtArrayCodec.read(content());
        }

        /** The content, or this stream if it has to be read in the ordinary way. Valid until this is closed. */
        DataInputStream content() throws IOException {
            DataInputStream content = in instanceof RegionInput compressed ? compressed.decompress() : null;
            return content != null ? content : this;
        }
    }

    private DataInputStream decompress() throws IOException {
        if (in.getClass() != ByteArrayInputStream.class || inf.getBytesRead() != 0 || buffers != null) return null;
        Buffers taken = spare.get();
        if (taken == null) taken = new Buffers();
        else spare.remove();
        in.mark(0);
        try {
            int size = decompress(taken);
            if (size < 0) return null;
            buffers = taken;
            return new DataInputStream(new ByteArrayInputStream(taken.content, 0, size));
        } catch (DataFormatException damaged) {
            return null;
        } finally {
            if (buffers == null) {
                inf.reset();
                in.reset();
                spare.set(taken);
            }
        }
    }

    /** Returns the size of the content, or -1 if it is too large or ends too early. */
    private int decompress(Buffers buffers) throws IOException, DataFormatException {
        ByteBuffer content = buffers.directContent.clear();
        while (!inf.finished()) {
            if (!content.hasRemaining() || inf.needsDictionary()) return -1;
            if (inf.needsInput()) {
                int count = in.read(buffers.sector);
                if (count <= 0) return -1;
                inf.setInput(buffers.directSector
                        .clear()
                        .put(buffers.sector, 0, count)
                        .flip());
            }
            if (inf.inflate(content) == 0 && !inf.finished() && !inf.needsInput()) return -1;
        }
        int size = content.position();
        content.flip().get(buffers.content, 0, size);
        return size;
    }

    @Override
    public void close() throws IOException {
        super.close();
        if (buffers != null && spare.get() == null) spare.set(buffers);
        buffers = null;
    }
}
