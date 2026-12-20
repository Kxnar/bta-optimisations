package dev.kxnar.bta.mixin;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import java.util.*;
import net.minecraft.client.world.WorldClient;
import net.minecraft.client.world.chunk.provider.ChunkProviderThreadedClient;
import net.minecraft.core.entity.player.Player;
import net.minecraft.core.world.*;
import net.minecraft.core.world.config.spawning.SpawnerConfig;
import net.minecraft.core.world.pos.ChunkPos;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=SpawnerMobs.class, remap=false)
abstract class SpawnMixin {
    @Shadow @Final private static Set<ChunkPos> ELIGIBLE_CHUNKS_FOR_SPAWNING;
    @Unique private static final ChunkPos[] opt$window = new ChunkPos[289];

    // Only the temporary coordinates are retained across calls. Repopulate the same
    // fastutil set after Java clears it, preserving every loaded lookup, including misses.
    @Redirect(method="performSpawning", at=@At(value="INVOKE",
            target="Ljava/util/List;size()I", ordinal=0), allow=1)
    private static int opt$window(List<Player> players, World world, SpawnerConfig config) {
        int n = players.size();
        if (n != 1 || players.getClass() != ObjectArrayList.class || world.getClass() != WorldClient.class
                || world.getChunkProvider().getClass() != ChunkProviderThreadedClient.class
                || ELIGIBLE_CHUNKS_FOR_SPAWNING.getClass() != ObjectOpenHashSet.class
                || !ELIGIBLE_CHUNKS_FOR_SPAWNING.isEmpty()) return n;
        var center = new ChunkPos(players.get(0));
        int k = 0;
        for (int dx = -8; dx <= 8; ++dx) for (int dz = -8; dz <= 8; ++dz) {
            ChunkPos point = opt$window[k];
            if (point == null) opt$window[k] = point = new ChunkPos();
            if (world.isChunkLoaded(center.add(dx, dz, point))) ELIGIBLE_CHUNKS_FOR_SPAWNING.add(point);
            k++;
        }
        return 0;
    }
}
