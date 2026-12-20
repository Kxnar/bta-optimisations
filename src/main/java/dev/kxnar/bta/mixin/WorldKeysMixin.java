package dev.kxnar.bta.mixin;

import net.minecraft.client.world.WorldClient;
import net.minecraft.client.world.chunk.provider.ChunkProviderThreadedClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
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
abstract class WorldKeysMixin {
    @Shadow @Final private ChunkProvider chunkProvider;
    @Unique private final Thread opt$reader=Thread.currentThread();
    @Unique private ChunkPos[] opt$keys;

    @Inject(method="<init>(Lnet/minecraft/core/world/Dimension;Lnet/minecraft/core/world/save/LevelStorage;Lnet/minecraft/core/world/settings/WorldConfiguration;Lnet/minecraft/core/world/save/LevelData;Lnet/minecraft/core/world/save/DimensionData;)V",
            at=@At(value="FIELD",
                target="Lnet/minecraft/core/world/World;chunkProvider:Lnet/minecraft/core/world/chunk/provider/ChunkProvider;",
                opcode=181, shift=At.Shift.AFTER), allow=1)
    private void opt$initKeys(CallbackInfo ci) {
        if (((Object)this).getClass() == WorldClient.class
                && chunkProvider != null
                && chunkProvider.getClass() == ChunkProviderThreadedClient.class) {
            opt$keys = new ChunkPos[1024];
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
        if (Thread.currentThread()!=opt$reader || (table=opt$keys)==null) return new ChunkPos(x,z);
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
