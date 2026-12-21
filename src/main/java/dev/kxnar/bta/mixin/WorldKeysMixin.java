package dev.kxnar.bta.mixin;

import net.minecraft.client.world.WorldClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import net.minecraft.core.world.chunk.Chunk;
import dev.kxnar.bta.Neighbourhood;
import net.minecraft.core.world.pos.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Owner-local cache of immutable ChunkPos keys for the pinned threaded provider.
 * Precomputing the provider check once avoids repeated virtual checks and
 * unstable_if deoptimizations when the chunk generation thread queries World.
 */
@Mixin(value=World.class, remap=false)
abstract class WorldKeysMixin implements dev.kxnar.bta.SpawnSession.Guard {
    @Shadow @Final private java.util.List<?> listeners;
    public boolean btaopt$detached() { return listeners.isEmpty(); }
    @Shadow @Final private ChunkProvider chunkProvider;
    @Unique private final Thread opt$reader=Thread.currentThread();
    @Unique private ChunkPos[] opt$keys;
    @Unique private Neighbourhood opt$area;

    @Redirect(method="getChunk(Lnet/minecraft/core/world/pos/ChunkPosc;)Lnet/minecraft/core/world/chunk/Chunk;",
            at=@At(value="INVOKE",target="Lnet/minecraft/core/world/chunk/provider/ChunkProvider;provideChunk(Lnet/minecraft/core/world/pos/ChunkPosc;Z)Lnet/minecraft/core/world/chunk/Chunk;"),allow=1)
    private Chunk opt$get(ChunkProvider provider,ChunkPosc key,boolean priority) {
        if (opt$area!=null && key instanceof ChunkPos p) {
            Chunk hit=opt$area.btaopt$hit(p,false);
            if (hit!=null) return hit;
        }
        return provider.provideChunk(key,priority);
    }

    @Redirect(method="isChunkLoaded(Lnet/minecraft/core/world/pos/ChunkPosc;)Z",
            at=@At(value="INVOKE",target="Lnet/minecraft/core/world/chunk/provider/ChunkProvider;isChunkLoaded(Lnet/minecraft/core/world/pos/ChunkPosc;)Z"),allow=1)
    private boolean opt$test(ChunkProvider provider,ChunkPosc key) {
        return opt$area!=null && key instanceof ChunkPos p && opt$area.btaopt$hit(p,true)!=null
                || provider.isChunkLoaded(key);
    }

    @Inject(method="<init>(Lnet/minecraft/core/world/Dimension;Lnet/minecraft/core/world/save/LevelStorage;Lnet/minecraft/core/world/settings/WorldConfiguration;Lnet/minecraft/core/world/save/LevelData;Lnet/minecraft/core/world/save/DimensionData;)V",
            at=@At(value="FIELD",
                target="Lnet/minecraft/core/world/World;chunkProvider:Lnet/minecraft/core/world/chunk/provider/ChunkProvider;",
                opcode=181, shift=At.Shift.AFTER), allow=1)
    private void opt$initKeys(CallbackInfo ci) {
        if (((Object)this).getClass() == WorldClient.class
                && chunkProvider != null
                && dev.kxnar.bta.StreamProvider.supported(chunkProvider.getClass())) {
            opt$keys = new ChunkPos[1024];
            if (chunkProvider instanceof Neighbourhood area && area.btaopt$residents()!=null
                    && !Boolean.getBoolean("btaopt.disable.directKeys")) opt$area=area;
        }
    }

    @Redirect(method={"getChunk(Lnet/minecraft/core/world/pos/TilePosc;)Lnet/minecraft/core/world/chunk/Chunk;",
            "isBlockLoaded(Lnet/minecraft/core/world/pos/TilePosc;)Z"},
            at=@At(value="NEW",target="(Lnet/minecraft/core/world/pos/TilePosc;)Lnet/minecraft/core/world/pos/ChunkPos;"),
            require=2,allow=2)
    private ChunkPos opt$tile(TilePosc pos) { return opt$lookup(pos.x()>>4,pos.z()>>4); }

    @Redirect(method={"getChunkFromChunkCoords","isChunkLoaded(II)Z"},
            at=@At(value="NEW",target="(II)Lnet/minecraft/core/world/pos/ChunkPos;"),require=2,allow=2)
    private ChunkPos opt$column(int x,int z) { return opt$lookup(x,z); }

    @Unique private ChunkPos opt$lookup(int x,int z) {
        ChunkPos[] table;
        if ((table=opt$keys)==null || (chunkProvider instanceof dev.kxnar.bta.StreamProvider stream
                ? !stream.owns() : Thread.currentThread()!=opt$reader)) return new ChunkPos(x,z);
        int slot=(x&31)|((z&31)<<5);
        ChunkPos key=table[slot];
        if (key!=null && key.x==x && key.z==z) return key;
        return opt$fill(table, slot, x, z);
    }

    @Unique private static ChunkPos opt$fill(ChunkPos[] table, int slot, int x, int z) {
        ChunkPos key = new ChunkPos(x, z);
        table[slot] = key;
        return key;
    }
}
