package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Neighbourhood;
import dev.kxnar.bta.Requests;
import dev.kxnar.bta.FrameStream;
import dev.kxnar.bta.DecorationCounts;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.ProgressListener;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.provider.ChunkProviderThreaded;
import net.minecraft.core.world.pos.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value=ChunkProviderThreaded.class, remap=false)
abstract class ResidencyMixin implements Neighbourhood,FrameStream,dev.kxnar.bta.StreamProvider.Hooks {
    @Shadow private Chunk loadChunk(ChunkPosc pos) { throw new AssertionError(); }
    @Shadow private boolean handleDecoration(Chunk c) { throw new AssertionError(); }
    @Shadow private void saveChunk(Chunk c) { throw new AssertionError(); }
    public Chunk btaopt$read(ChunkPosc key) { return loadChunk(key); }
    public void btaopt$insert(Chunk c) { addChunk(c); }
    public void btaopt$populate(Chunk c) { handleDecoration(c); }
    public void btaopt$persist(Chunk c) { saveChunk(c); }

    @Shadow private void addChunk(Chunk chunk) { throw new AssertionError(); }
    @Unique private long opt$delivered;
    @Unique private boolean opt$publishing;

    public boolean btaopt$emptyProbe(int x,int z) {
        if (!opt$local() || world.findingSpawnPoint || chunkOver==null || Minecraft.getMinecraft().thePlayer!=null
                || lastQueriedChunkPos.equals(x,z) || Math.abs((long)x-chunkOver.x)<=2 && Math.abs((long)z-chunkOver.z)<=2)
            return false;
        synchronized (loadedChunks) {
            return !loadedChunks.containsKey(opt$query.set(x,z));
        }
    }

    public boolean btaopt$full() {
        synchronized (preparedUndecoratedChunks) { return preparedUndecoratedChunks.size()>=48; }
    }

    // Only the prepared prefix of tick(), under its original monitor. Keep
    // neighbour retries, eviction and tickCount exclusively on the tick path.
    public void btaopt$publish() {
        if (!FrameStream.INSERT || !opt$local() || opt$publishing || world.findingSpawnPoint
                || world.getLightingEngine().pendingUpdates()!=0) return;
        synchronized (preparedUndecoratedChunks) {
            if (preparedUndecoratedChunks.isEmpty()) return;
            opt$publishing=true;
            try {
                long start=System.nanoTime();
                var iter=preparedUndecoratedChunks.values().iterator();
                for (int n=0;n<FrameStream.MAX_COLUMNS && iter.hasNext();n++) {
                    Chunk chunk=iter.next();
                    if (chunk.getClass()!=Chunk.class || chunk.world!=world || !isChunkValid(chunk.pos)) break;
                    addChunk(chunk);
                    iter.remove();
                    opt$delivered++;
                    if (System.nanoTime()-start>=FrameStream.INSERT_NS) break;
                }
            } finally { opt$publishing=false; }
        }
    }

    @Shadow @Final protected World world;
    @Shadow protected ChunkPos chunkOver;
    @Shadow protected ChunkPos lastQueriedChunkPos;
    @Shadow protected Chunk lastQueriedChunk;

    // In the pinned provider isChunkLoaded and provideChunk both return immediately
    // on this exact key. Do not remember a second result across neighbouring reads.
    public Chunk btaopt$current(int x, int z) {
        if (!opt$local() || !(genThread instanceof dev.kxnar.bta.NoiseWindow.Demand demand)
                || !demand.btaopt$parked() || !lastQueriedChunkPos.equals(x, z)) return null;
        Chunk current = lastQueriedChunk;
        return current != null && current.world == world && current.isAtLocation(x,z)
                && demand.btaopt$parked() ? current : null;
    }
    @Unique private final ChunkPos opt$query=new ChunkPos();
    @Unique private int opt$probes;

    // isChunkLoaded performs containsKey then get on a hit. Its positive result
    // also updates the provider's last query, which the caller may immediately use.
    public boolean btaopt$probe(int x,int z) {
        if (!opt$local() || !(genThread instanceof dev.kxnar.bta.NoiseWindow.Demand demand)
                || !demand.btaopt$parked() || loadedChunks.getClass()!=it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap.class)
            return world.isChunkLoaded(x,z);
        if (lastQueriedChunkPos.equals(x,z)) return true;
        opt$query.set(x,z);
        Chunk hit;
        synchronized (loadedChunks) {
            hit=loadedChunks.get(opt$query);
            if (opt$audit && (hit!=null)!=loadedChunks.containsKey(new ChunkPos(x,z)))
                throw new AssertionError("resident lookup");
        }
        if (opt$audit && ++opt$probes==1000) System.out.println("AUDIT resident probes=1000");
        if (hit==null) return false;
        lastQueriedChunkPos=opt$key(opt$query);
        lastQueriedChunk=hit;
        return true;
    }

    @Shadow @Final protected Map<ChunkPos,Chunk> loadedChunks;
    @Shadow @Final protected Map<ChunkPos,Chunk> preparedUndecoratedChunks;
    @Shadow @Final protected ChunkProviderThreaded.ChunkGenThread genThread;

    // The pinned client closes the provider after entity and chunk unload. The old
    // terrain thread can still own a region read or generator call at that point.
    @Inject(method="close", at=@At("RETURN"), allow=1)
    private void opt$join(CallbackInfo ci) {
        if (!opt$local() || !(genThread instanceof dev.kxnar.bta.NoiseWindow.Demand demand)
                || !demand.btaopt$window().closed() || Thread.holdsLock(loadedChunks)
                || Thread.holdsLock(preparedUndecoratedChunks)) return;
        if (FrameStream.INSERT) System.out.println("BTA stream frame_columns="+opt$delivered);
        boolean interrupted = false;
        try {
            while (genThread.isAlive()) {
                try { genThread.join(); }
                catch (InterruptedException ex) { interrupted = true; }
            }
            // A load already in flight can publish after Java clears this map.
            // Never discard prepared chunks in a provider still holding residents.
            synchronized (loadedChunks) {
                if (!loadedChunks.isEmpty()) return;
            }
            synchronized (preparedUndecoratedChunks) {
                preparedUndecoratedChunks.clear();
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
    // Direct-mapped positive hints. The authoritative map still owns ordering,
    // misses and all insert/remove operations. Aliases can only cost a lookup.
    @Unique private final Requests.Residents opt$residents=new Requests.Residents();
    public Requests.Residents btaopt$residents() {
        return dev.kxnar.bta.StreamProvider.supported(((Object)this).getClass()) && world.getClass()==WorldClient.class
                && loadedChunks.getClass()==it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap.class ? opt$residents:null;
    }

    // The game thread is the sole publisher and evictor. Return only a
    // positive coordinate match. A different undecorated key must still
    // execute provideChunk's synchronous attempt at decoration.
    public Chunk btaopt$hit(ChunkPos key,boolean allowUndecorated) {
        if (!opt$local() || opt$customChunk) return null;
        if (key.equals(lastQueriedChunkPos)) return lastQueriedChunk;
        Chunk hit=opt$nearby[opt$slot(key.x,key.z)];
        if (hit==null || !hit.pos.equals(key.x,key.z) || !allowUndecorated && !hit.isTerrainPopulated) return null;
        if (opt$audit && loadedChunks.get(key)!=hit) throw new AssertionError("stale chunk read");
        lastQueriedChunkPos=opt$key(key);
        lastQueriedChunk=hit;
        return hit;
    }

    @Unique private final Chunk[] opt$nearby=new Chunk[64*64];

    @Unique private static int opt$slot(int x,int z) { return (x&63) | (z&63)<<6; }

    @Unique private Chunk opt$hit(Object key) {
        if (!(key instanceof ChunkPos p) || !opt$local()) return null;
        Chunk c=opt$nearby[opt$slot(p.x,p.z)];
        if (c==null || !c.pos.equals(p.x,p.z)) return null;
        if (opt$audit && loadedChunks.get(p)!=c) throw new AssertionError("stale chunk slot");
        return c;
    }

    @Redirect(method={"provideChunk","isChunkLoaded"},at=@At(value="INVOKE",
            target="Ljava/util/Map;get(Ljava/lang/Object;)Ljava/lang/Object;"),require=2,allow=2)
    private Object opt$lookup(Map<ChunkPos,Chunk> map,Object key) {
        Chunk hit=opt$hit(key);
        return hit==null?map.get(key):hit;
    }

    @Redirect(method="isChunkLoaded",at=@At(value="INVOKE",
            target="Ljava/util/Map;containsKey(Ljava/lang/Object;)Z"),allow=1)
    private boolean opt$membership(Map<ChunkPos,Chunk> map,Object key) {
        return opt$hit(key)!=null || map.containsKey(key);
    }

    @Unique private ChunkPos[] opt$positions;
    @Shadow protected abstract boolean isChunkValid(ChunkPosc pos);
    @Unique private final LongOpenHashSet opt$deadlineSquares = new LongOpenHashSet();
    @Unique private final LongOpenHashSet opt$surrounded = new LongOpenHashSet();
    @Unique private final Thread opt$owner = Thread.currentThread();
    @Unique private boolean opt$valid, opt$checking;
    @Unique private int opt$x, opt$z, opt$distance;
    @Unique private ChunkPos opt$forced;
    @Unique private static final boolean opt$audit = Boolean.getBoolean("btaopt.audit");

    @Unique private boolean opt$local() {
        if ((Object)this instanceof dev.kxnar.bta.StreamProvider stream) return stream.owns();
        return dev.kxnar.bta.StreamProvider.supported(((Object)this).getClass())
                && world.getClass() == WorldClient.class && opt$owner == Thread.currentThread();
    }

    @Unique private boolean opt$customChunk;
    @Unique private final DecorationCounts opt$neighbours = new DecorationCounts();
    @Unique private int opt$evictedX, opt$evictedZ;
    @Unique private final ChunkPos[] opt$lastPositions = new ChunkPos[1024];

    // These copies only serve the provider's private last-query key. They are never
    // passed to decorators and are never mutated, even when the source cursor moves.
    @Redirect(method={"provideChunk","isChunkLoaded"}, at=@At(value="NEW", target=
        "(Lnet/minecraft/core/world/pos/ChunkPosc;)Lnet/minecraft/core/world/pos/ChunkPos;"), require=2, allow=2)
    private ChunkPos opt$key(ChunkPosc cursor) {
        if (!opt$local() || cursor.getClass() != ChunkPos.class) return new ChunkPos(cursor);
        int index = (cursor.x() & 31) | (cursor.z() & 31) << 5;
        var key = opt$lastPositions[index];
        if (key == null || !key.equals(cursor.x(), cursor.z()))
            opt$lastPositions[index] = key = new ChunkPos(cursor);
        return key;
    }

    @Redirect(method="addChunk", at=@At(value="INVOKE", target=
            "Ljava/util/Map;put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"), allow=1)
    private Object opt$record(Map<ChunkPos, Chunk> loaded, Object key, Object value) {
        var pos = (ChunkPos)key;
        Chunk previous = loaded.put(pos, (Chunk)value);
        opt$residents.add(pos);
        opt$nearby[opt$slot(pos.x,pos.z)]=value.getClass()==Chunk.class?(Chunk)value:null;
        if (previous == null && opt$local()) opt$neighbours.change(pos.x, pos.z, 1);
        else opt$neighbours.invalidate();
        return previous;
    }

    @Redirect(method="tick", at=@At(value="INVOKE",
            target="Lnet/minecraft/core/world/chunk/Chunk;onUnload()V"), allow=1)
    private void opt$unloading(Chunk chunk) {
        opt$evictedX = chunk.pos.x;
        opt$evictedZ = chunk.pos.z;
        chunk.onUnload();
    }

    @Inject(method="handleDecoration", at=@At(value="FIELD", ordinal=0,
            target="Lnet/minecraft/core/world/chunk/provider/ChunkProviderThreaded;loadedChunks:Ljava/util/Map;"),
            cancellable=true, allow=1)
    private void opt$missing(Chunk chunk, CallbackInfoReturnable<Boolean> cir) {
        if (!opt$local()) return;
        synchronized (loadedChunks) {
            var c = chunk.pos;
            boolean missing = opt$neighbours.incomplete(c.x, c.z, loadedChunks.size());
            if (opt$audit && missing) {
                boolean ready = true;
                for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) {
                    if ((x|z) != 0 && !loadedChunks.containsKey(new ChunkPos(c.x+x,c.z+z))) ready = false;
                }
                if (ready) throw new AssertionError("missed decoration");
            }
            if (missing) cir.setReturnValue(false);
        }
    }

    @Redirect(method="unloadAllChunks",at=@At(value="INVOKE",target="Ljava/lang/System;gc()V"),allow=1)
    private void opt$collect() {
        if (!opt$local() || Boolean.getBoolean("btaopt.disable.SessionMixin")) System.gc();
    }

    @Inject(method="unloadAllChunks", at=@At("RETURN"), allow=1)
    private void opt$empty(CallbackInfo ci) {
        Arrays.fill(opt$nearby,null);
        opt$residents.clear();
        opt$neighbours.clear();
    }


    // The first traversal only computes a denominator for the progress listener. With
    // no listener the second traversal alone visits all eligible chunks in stock order.
    @Redirect(method="saveChunks", at=@At(value="INVOKE", ordinal=0,
        target="Ljava/util/Collection;iterator()Ljava/util/Iterator;"), allow=1)
    private Iterator<Chunk> opt$progress(Collection<Chunk> chunks, boolean immediate, ProgressListener progress) {
        if (progress == null && !opt$customChunk && opt$local()) return Collections.emptyIterator();
        return chunks.iterator();
    }

    @Inject(method="addChunk", at=@At("HEAD"), allow=1)
    private void opt$arrival(Chunk chunk, CallbackInfo ci) {
        if (chunk.getClass() != Chunk.class) opt$customChunk = true;
        else if ((Object)this instanceof dev.kxnar.bta.StreamProvider
                && (!(chunk instanceof dev.kxnar.bta.ColumnStage.Slot slot) || slot.btaopt$plan()==null))
            dev.kxnar.bta.SharedLight.accept(chunk);
        opt$positions = null;
        opt$valid = opt$checking = false;
    }

    @Inject(method="unloadAllChunks", at=@At("HEAD"), allow=1)
    private void opt$clear(CallbackInfo ci) {
        opt$positions = null;
        opt$valid = opt$checking = false;
        opt$surrounded.clear();
        opt$deadlineSquares.clear();
    }

    @Redirect(method="tick", at=@At(value="INVOKE", target="Ljava/util/Iterator;remove()V", ordinal=1), allow=1)
    private void opt$removed(Iterator<?> entries) {
        entries.remove();
        btaopt$evicted(opt$evictedX,opt$evictedZ);
    }

    public void btaopt$evicted(int x,int z) {
        opt$residents.remove(x,z);
        opt$nearby[opt$slot(x,z)]=null;
        if (opt$local()) opt$neighbours.change(x, z, -1);
        else opt$neighbours.invalidate();
        opt$positions = null;
        opt$valid = opt$checking = false;
        opt$surrounded.clear();
        opt$deadlineSquares.clear();
    }

    // Only the final eviction sweep is elided. Preparation, publication, decoration
    // and tick counters remain ahead of this point and execute on every tick.
    @Redirect(method="tick", at=@At(value="INVOKE", target="Ljava/util/Map;entrySet()Ljava/util/Set;"), allow=1)
    private Set<Map.Entry<ChunkPos,Chunk>> opt$residents(Map<ChunkPos,Chunk> loaded) {
        return btaopt$sweep(loaded);
    }

    public Set<Map.Entry<ChunkPos,Chunk>> btaopt$sweep(Map<ChunkPos,Chunk> loaded) {
        opt$checking = false;
        if (!opt$local() || Minecraft.getMinecraft().thePlayer == null) {
            opt$valid = false;
            return loaded.entrySet();
        }
        var player = Minecraft.getMinecraft().thePlayer;
        // The provider truncates before shifting, unlike random tick coordinates.
        int x = (int)player.x >> 4, z = (int)player.z >> 4;
        int distance = world.renderDistance();
        if (opt$valid && x == opt$x && z == opt$z && distance == opt$distance
                && Objects.equals(chunkOver, opt$forced)) {
            if (opt$audit) for (var key : loaded.keySet())
                if (!isChunkValid(key)) throw new AssertionError("invalid resident " + key);
            return Collections.emptySet();
        }
        opt$x = x;
        opt$z = z;
        opt$distance = distance;
        opt$forced = chunkOver == null ? null : new ChunkPos(chunkOver);
        opt$valid = false;
        opt$checking = true;
        return loaded.entrySet();
    }

    @Inject(method="tick", at=@At("RETURN"), allow=1)
    private void opt$checked(CallbackInfoReturnable<Boolean> cir) { btaopt$checked(); }
    public void btaopt$checked() {
        if (opt$checking) opt$valid = true;
        opt$checking = false;
    }

    public ChunkPos[] btaopt$positions(long area) {
        if (!opt$local() || area <= 4L * loadedChunks.size()) return null;
        if (opt$positions == null) {
            synchronized (loadedChunks) {
                ChunkPos[] keys = loadedChunks.keySet().toArray(new ChunkPos[0]);
                Arrays.sort(keys, Comparator.comparingInt((ChunkPos p) -> p.x).thenComparingInt(p -> p.z));
                opt$positions = keys;
            }
        }
        return opt$positions;
    }

    // A positive answer is monotonic until the next eviction. Never remember a miss.
    public boolean btaopt$loaded(int x, int z, int maxX, int maxZ) {
        long key = ((long)x << 32) | (z & 0xffffffffL);
        if (!opt$local()) return world.areBlocksLoaded(x << 4, 0, z << 4, maxX << 4, 255, maxZ << 4);
        LongOpenHashSet complete;
        if (maxX-x==4 && maxZ-z==4) complete=opt$surrounded;
        else if (maxX-x==1 && maxZ-z==1) complete=opt$deadlineSquares;
        else return world.areBlocksLoaded(x<<4,0,z<<4,maxX<<4,255,maxZ<<4);
        if (complete.contains(key)) {
            if (opt$audit && !world.areBlocksLoaded(x << 4, 0, z << 4, maxX << 4, 255, maxZ << 4))
                throw new AssertionError("invalid neighbourhood");
            // Retain the last-queried chunk side effect of the successful walk.
            return world.isChunkLoaded(maxX, maxZ);
        }
        if (!world.areBlocksLoaded(x << 4, 0, z << 4, maxX << 4, 255, maxZ << 4)) return false;
        complete.add(key);
        return true;
    }
}
