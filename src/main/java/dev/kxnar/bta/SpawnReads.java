package dev.kxnar.bta;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.entity.player.Player;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.TilePos;

/**
 * Parallel speculative disk+zlib prefetch for the 5x5 prepareLevel spawn square
 * followed immediately by the outer +-3 ring (7x7 total) needed during Frame 1's
 * ChunkCache rebuilds. Every accepted Page is verified byte-for-byte against the
 * authoritative RegionFile stream before its inflated bytes are used.
 */
public final class SpawnReads implements AutoCloseable {
    private record Region(int x,int z,boolean outer) {}
    private record Task(int x, int z, CompletableFuture<RegionReadAhead.Page> future) {}

    private static final ThreadLocal<SpawnReads> ACTIVE = new ThreadLocal<>();
    private static final ThreadPoolExecutor POOL = new ThreadPoolExecutor(2, 2, 3, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(2), task -> {
                Thread t = new Thread(null, task, "BTA spawn read", 0L, false);
                t.setDaemon(true);
                return t;
            });
    static { POOL.allowCoreThreadTimeOut(true); }

    private final World world;
    private final int centerX, centerZ;
    private final ConcurrentHashMap<Long, CompletableFuture<RegionReadAhead.Page>> pages = new ConcurrentHashMap<>(64);
    private boolean started;
    private int decoded;
    private final List<CompletableFuture<Void>> workers=new ArrayList<>(2);
    private volatile boolean closed;

    private SpawnReads(World world, int centerX, int centerZ) {
        this.world = world;
        this.centerX = centerX;
        this.centerZ = centerZ;
    }

    public static SpawnReads begin(WorldClient world, Player player) {
        closeActive();
        if (world == null || world.getClass() != WorldClient.class || world.isNewWorld
                || !dev.kxnar.bta.StreamProvider.supported(world.getChunkProvider().getClass())
                || Runtime.getRuntime().availableProcessors() < 4 || Boolean.getBoolean("btaopt.disable.spawnReads"))
            return null;
        int sx, sz;
        if (player != null) {
            sx = Math.floorDiv((int) player.x, 16);
            sz = Math.floorDiv((int) player.z, 16);
        } else {
            TilePos sp = world.getSpawnPoint();
            sx = Math.floorDiv(sp.x, 16);
            sz = Math.floorDiv(sp.z, 16);
        }
        SpawnReads scope = new SpawnReads(world, sx, sz);
        ACTIVE.set(scope);
        return scope;
    }

    public static SpawnReads begin(WorldClient world) {
        return begin(world, null);
    }

    void bind() { ACTIVE.set(this); }

    public static void closeActive() {
        SpawnReads active = ACTIVE.get();
        if (active != null) active.close();
    }

    private static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    private void startBatch(File dir, int firstX, int firstZ) {
        started = true;
        if (dir == null || dir.getClass() != File.class) return;
        Path worldPath = dir.toPath();
        // Schedule the 5x5 prepareLevel square FIRST so prepareLevel never waits on
        // outer chunks, followed immediately by the 24 outer +-3 ring chunks for Frame 1.
        List<int[]> targets = new ArrayList<>(49);
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                int cx = centerX + dx, cz = centerZ + dz;
                if (cx == firstX && cz == firstZ) continue;
                targets.add(new int[]{cx, cz});
            }
        }
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                if (Math.abs(dx) <= 2 && Math.abs(dz) <= 2) continue;
                int cx = centerX + dx, cz = centerZ + dz;
                if (cx == firstX && cz == firstZ) continue;
                targets.add(new int[]{cx, cz});
            }
        }
        List<Task> even = new ArrayList<>(25), odd = new ArrayList<>(24);
        for (int i = 0; i < targets.size(); i++) {
            int[] pos = targets.get(i);
            var fut = new CompletableFuture<RegionReadAhead.Page>();
            pages.put(key(pos[0], pos[1]), fut);
            ((i & 1) == 0 ? even : odd).add(new Task(pos[0], pos[1], fut));
        }
        submitBatch(worldPath, even);
        submitBatch(worldPath, odd);
    }

    private void submitBatch(Path worldPath, List<Task> batch) {
        if (batch.isEmpty()) return;
        try {
            workers.add(CompletableFuture.runAsync(() -> readBatch(worldPath,batch),POOL));
        } catch (RejectedExecutionException busy) {
            completeNull(batch);
        }
    }

    private void readBatch(Path worldPath, List<Task> batch) {
        Map<Region, List<Task>> byRegion = new LinkedHashMap<>();
        for (Task t : batch) {
            // A region boundary must not promote an outer request above a
            // blocking spawn column in another region.
            boolean outer=Math.max(Math.abs(t.x-centerX),Math.abs(t.z-centerZ))>2;
            byRegion.computeIfAbsent(new Region(t.x>>5,t.z>>5,outer), k -> new ArrayList<>()).add(t);
        }
        Path regionDir = worldPath.resolve("region");
        Inflater inflater = new Inflater();
        ByteBuffer header = ByteBuffer.allocate(4096);
        var scratch=new RegionReadAhead.Page();
        try {
            boolean dirOk = Files.isDirectory(regionDir, LinkOption.NOFOLLOW_LINKS);
            for (var entry : byRegion.entrySet()) {
                List<Task> list = entry.getValue();
                int rx=entry.getKey().x,rz=entry.getKey().z;
                Path path = regionDir.resolve("r." + rx + "." + rz + ".mcr");
                if (closed || !dirOk || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    completeNull(list);
                    continue;
                }
                try (SeekableByteChannel ch = Files.newByteChannel(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                    long fileSize = ch.size();
                    if (fileSize < 4096) { completeNull(list); continue; }
                    header.clear();
                    while (header.hasRemaining()) if (ch.read(header) <= 0) break;
                    if (header.hasRemaining()) { completeNull(list); continue; }
                    header.flip();
                    for (Task t : list) {
                        if (closed || t.future.isDone()) { t.future.complete(null); continue; }
                        RegionReadAhead.Page page = readChunk(ch, fileSize, header, t.x, t.z, inflater,scratch);
                        t.future.complete(page);
                    }
                } catch (IOException | RuntimeException e) {
                    completeNull(list);
                }
            }
        } finally {
            completeNull(batch);
            inflater.end();
        }
    }

    private static void completeNull(List<Task> list) {
        for (int i = 0; i < list.size(); i++) list.get(i).future.complete(null);
    }

    private static RegionReadAhead.Page readChunk(SeekableByteChannel ch, long fileSize, ByteBuffer header,
                                                  int x, int z, Inflater inflater, RegionReadAhead.Page page) {
        int slot = (x & 31) + ((z & 31) << 5);
        int location = header.getInt(slot * 4);
        int sector = location >>> 8, count = location & 255;
        long offset = sector * 4096L;
        if (sector < 2 || count == 0 || offset + count * 4096L > fileSize) return null;
        try {
            ch.position(offset);
            ByteBuffer buf = ByteBuffer.wrap(page.encoded);
            buf.limit(5);
            while (buf.hasRemaining()) if (ch.read(buf) <= 0) return null;
            buf.flip();
            int len = buf.getInt() - 1;
            if (buf.get() != 2 || len <= 0 || len > page.encoded.length || len + 5 > count * 4096) return null;
            page.length = len;
            buf.clear().limit(len);
            while (buf.hasRemaining()) if (ch.read(buf) <= 0) return null;
            inflater.reset();
            inflater.setInput(page.encoded, 0, len);
            int size = 0;
            while (!inflater.finished()) {
                if (size == page.plain.length) return null;
                int n = inflater.inflate(page.plain, size, page.plain.length - size);
                if (n == 0 && !inflater.finished()) return null;
                size += n;
            }
            page.size = size;
            return new RegionReadAhead.Page(page);
        } catch (DataFormatException | IOException | RuntimeException stale) {
            return null;
        }
    }

    public static void forecast(World world, File dir, int x, int z, RegionInput.Source actual) {
        var scope = ACTIVE.get();
        if (scope == null || scope.world != world || actual == null) return;
        if (!scope.started) {
            scope.startBatch(dir, x, z);
            return;
        }
        var fut = scope.pages.remove(key(x, z));
        if (fut != null) {
            // A blocking read owns its compressed sector already. Claim a
            // ready page, or decode directly instead of waiting on older work.
            RegionReadAhead.Page page=fut.getNow(null);
            if (page==null) fut.complete(null);
            if (page!=null && actual.accept(page) && page.decoded!=null) scope.decoded++;
            if (scope.pages.isEmpty()) scope.close();
        }
    }

    @Override public void close() {
        closed = true;
        if (ACTIVE.get() == this) ACTIVE.remove();
        for (var fut : pages.values()) fut.complete(null);
        pages.clear();
        for (var worker:workers) {
            try { worker.join(); }
            catch (CompletionException failed) {
                if (failed.getCause() instanceof Error fatal) throw fatal;
            }
        }
        workers.clear();
        if (started) System.out.println("SPAWN_READS decoded="+decoded);
    }
}
