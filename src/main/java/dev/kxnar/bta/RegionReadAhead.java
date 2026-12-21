package dev.kxnar.bta;

import java.io.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.zip.*;
import net.minecraft.core.world.pos.ChunkPos;

/** One speculative zlib read per generation thread, with no open file retained.
 * The actual loader always opens the requested sector in the original order.
 */
public final class RegionReadAhead {
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    public static final boolean ENABLED = AUDIT || Boolean.getBoolean("btaopt.readAhead");
    private static final Executor WORKER = new ThreadPoolExecutor(0,1,5,TimeUnit.SECONDS,
            new SynchronousQueue<>(),task -> {
                Thread t = new Thread(null,task,"BTA saved sector",0L,false);
                t.setDaemon(true);
                return t;
            });

    static final class Page {
        final byte[] encoded,plain;
        private final ByteBuffer buffer;
        com.mojang.nbt.tags.CompoundTag decoded;

        Page() {
            encoded=new byte[65536];
            plain=new byte[256*1024];
            buffer=ByteBuffer.wrap(encoded);
        }

        // A completed spawn job owns the exact compressed bytes for a
        // subsequent identity check. The large inflater slab stays on its lane.
        Page(Page source) {
            length=source.length;
            size=source.size;
            encoded=java.util.Arrays.copyOf(source.encoded,length);
            decoded=ChunkTag.prepare(source.plain,size);
            plain=decoded==null || AUDIT ? java.util.Arrays.copyOf(source.plain,size) : null;
            buffer=null;
        }
        int length, size;
        volatile boolean leased;

        private boolean fetch(SeekableByteChannel input, long offset, int bytes) throws IOException {
            input.position(offset);
            buffer.clear().limit(bytes);
            while (buffer.hasRemaining()) if (input.read(buffer) <= 0) return false;
            buffer.flip();
            return true;
        }

        boolean read(Path world, int x, int z) {
            var folder = world.resolve("region");
            var path = folder.resolve("r." + (x >> 5) + "." + (z >> 5) + ".mcr");
            try {
                if (!Files.isDirectory(folder,LinkOption.NOFOLLOW_LINKS)
                        || !Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)) return false;
                try (var input = Files.newByteChannel(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)) {
                    int slot = (x & 31) + ((z & 31) << 5);
                    if (!fetch(input,slot*4L,4)) return false;
                    int location = buffer.getInt();
                    int sector = location >>> 8, count = location & 255;
                    long offset = sector * 4096L;
                    if (sector < 2 || count == 0 || offset + count*4096L > input.size()
                            || !fetch(input,offset,5)) return false;
                    length = buffer.getInt()-1;
                    if (buffer.get() != 2 || length <= 0 || length > encoded.length
                            || length+5 > count*4096 || !fetch(input,offset+5,length)) return false;
                }
                var decoder = new Inflater();
                try {
                    decoder.setInput(encoded,0,length);
                    size = 0;
                    while (!decoder.finished()) {
                        if (size == plain.length) return false;
                        int n = decoder.inflate(plain,size,plain.length-size);
                        if (n == 0 && !decoder.finished()) return false;
                        size += n;
                    }
                    return true;
                } finally { decoder.end(); }
            } catch (DataFormatException | IOException | RuntimeException stale) {
                // The authoritative stream performs its own error handling.
                return false;
            }
        }
    }

    private final Executor executor;
    private final Page[] pages = new Page[2];
    private CompletableFuture<Boolean> inFlight;
    private Page filling;
    private int expectedX, expectedZ, hits, misses;
    private File expectedWorld;
    private boolean closed;

    public RegionReadAhead() { this(WORKER); }
    RegionReadAhead(Executor executor) { this.executor = executor; }

    private boolean drain() {
        try { return inFlight.join(); }
        finally { inFlight = null; }
    }

    public synchronized void advance(File world, int x, int z, RegionInput.Source source, ChunkPos next) {
        if (closed || world == null || world.getClass() != File.class) return;
        if (inFlight != null) {
            if (!inFlight.isDone()) return;
            boolean valid = drain();
            if (valid && x == expectedX && z == expectedZ && world.equals(expectedWorld)
                    && source != null && source.accept(filling)) {
                if (AUDIT && ++hits % 32 == 1)
                    System.out.println("AUDIT prepared region reads=" + hits + " misses=" + misses);
            } else if (AUDIT) misses++;
            filling = null;
            expectedWorld = null;
        }
        if (source == null || next == null || (x>>5) != (next.x>>5) || (z>>5) != (next.z>>5)) return;
        for (int i=0; i<pages.length; ++i) {
            if (pages[i] == null) pages[i] = new Page();
            Page page = pages[i];
            if (page.leased) continue;
            int nx = next.x, nz = next.z;
            try {
                inFlight = CompletableFuture.supplyAsync(() -> page.read(world.toPath(),nx,nz),executor);
                filling = page;
                expectedWorld = world;
                expectedX = nx;
                expectedZ = nz;
            } catch (RejectedExecutionException busy) { /* synchronous fallback on demand */ }
            return;
        }
    }

    public synchronized void idle() {
        if (inFlight != null) drain();
        filling = null;
        expectedWorld = null;
    }

    public synchronized void close() {
        closed = true;
        idle();
        pages[0] = pages[1] = null;
    }
}
