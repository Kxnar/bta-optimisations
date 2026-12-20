package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Neighbourhood;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.world.WorldClient;
import net.minecraft.client.world.chunk.provider.ChunkProviderThreadedClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.ProgressListener;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.provider.ChunkProviderThreaded;
import net.minecraft.core.world.pos.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value=ChunkProviderThreaded.class, remap=false)
abstract class ResidencyMixin implements Neighbourhood {
    @Shadow @Final protected World world;
    @Shadow protected ChunkPos chunkOver;
    @Shadow @Final protected Map<ChunkPos,Chunk> loadedChunks;
    @Unique private ChunkPos[] opt$positions;
    @Shadow protected abstract boolean isChunkValid(ChunkPosc pos);
    @Unique private final LongOpenHashSet opt$surrounded = new LongOpenHashSet();
    @Unique private final Thread opt$owner = Thread.currentThread();
    @Unique private boolean opt$valid, opt$checking;
    @Unique private int opt$x, opt$z, opt$distance;
    @Unique private ChunkPos opt$forced;
    @Unique private static final boolean opt$audit = Boolean.getBoolean("btaopt.audit");

    @Unique private boolean opt$local() {
        return ((Object)this).getClass() == ChunkProviderThreadedClient.class
                && world.getClass() == WorldClient.class && opt$owner == Thread.currentThread();
    }

    @Unique private boolean opt$customChunk;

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
        opt$positions = null;
        opt$valid = opt$checking = false;
    }

    @Inject(method="unloadAllChunks", at=@At("HEAD"), allow=1)
    private void opt$clear(CallbackInfo ci) {
        opt$positions = null;
        opt$valid = opt$checking = false;
        opt$surrounded.clear();
    }

    @Redirect(method="tick", at=@At(value="INVOKE", target="Ljava/util/Iterator;remove()V", ordinal=1), allow=1)
    private void opt$removed(Iterator<?> entries) {
        entries.remove();
        opt$positions = null;
        opt$valid = opt$checking = false;
        opt$surrounded.clear();
    }

    // Only the final eviction sweep is elided. Preparation, publication, decoration
    // and tick counters remain ahead of this point and execute on every tick.
    @Redirect(method="tick", at=@At(value="INVOKE", target="Ljava/util/Map;entrySet()Ljava/util/Set;"), allow=1)
    private Set<Map.Entry<ChunkPos,Chunk>> opt$residents(Map<ChunkPos,Chunk> loaded) {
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
    private void opt$checked(CallbackInfoReturnable<Boolean> cir) {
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
        if (opt$surrounded.contains(key)) {
            if (opt$audit && !world.areBlocksLoaded(x << 4, 0, z << 4, maxX << 4, 255, maxZ << 4))
                throw new AssertionError("invalid neighbourhood");
            // Retain the last-queried chunk side effect of the successful walk.
            return world.isChunkLoaded(maxX, maxZ);
        }
        if (!world.areBlocksLoaded(x << 4, 0, z << 4, maxX << 4, 255, maxZ << 4)) return false;
        opt$surrounded.add(key);
        return true;
    }
}
