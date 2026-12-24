package dev.kxnar.bta.mixin.entity;

import dev.kxnar.bta.world.ChunkStreamer;
import dev.kxnar.bta.world.LoadedChunkLookup;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.data.registry.Registries;
import net.minecraft.core.entity.player.Player;
import net.minecraft.core.world.SpawnerMobs;
import net.minecraft.core.world.World;
import net.minecraft.core.world.biome.Biome;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.config.spawning.SpawnerConfig;
import net.minecraft.core.world.pos.ChunkPos;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = SpawnerMobs.class, remap = false)
abstract class SpawnMixin {
    @Shadow
    @Final
    private static Set<ChunkPos> ELIGIBLE_CHUNKS_FOR_SPAWNING;

    @Unique
    private static final ChunkPos[] opt$window = new ChunkPos[289];

    @Unique
    private static final boolean opt$check = Boolean.getBoolean("btaopt.audit");

    @Unique
    private static int opt$corners;

    // Java just called isChunkLoaded for this position. Reuse the same last
    // query and read the live corner byte. The registry itself is already an
    // indexed list. Missing data must take the lazy generation and write path.
    @Redirect(
            method = "performSpawning",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/world/World;getBlockBiome(Lnet/minecraft/core/world/pos/TilePosc;)Lnet/minecraft/core/world/biome/Biome;"),
            allow = 1)
    private static Biome opt$biome(World world, TilePosc pos) {
        if (world.getClass() == WorldClient.class
                && pos.getClass() == TilePos.class
                && pos.inBounds(world)
                && pos.y() < 256
                && ((pos.x() | pos.z()) & 15) == 0
                && world.getChunkProvider() instanceof LoadedChunkLookup provider) {
            Chunk chunk = provider.btaopt$current(pos.x() >> 4, pos.z() >> 4);
            if (chunk != null && chunk.getClass() == Chunk.class) {
                ChunkSection section = chunk.getSection(pos.y() >> 4);
                if (section.getClass() == ChunkSection.class) {
                    int id = section.biome[(pos.y() & 8) << 5];
                    Biome biome = id < 0 ? null : Registries.BIOMES.getItemByNumericId(id);
                    if (biome != null) {
                        if (opt$check) {
                            if (biome != world.getBlockBiome(pos)) throw new AssertionError("spawn biome drift");
                            if (++opt$corners == 256) System.out.println("AUDIT spawn corners=256");
                        }
                        return biome;
                    }
                }
            }
        }
        return world.getBlockBiome(pos);
    }

    // Only the temporary coordinates are retained across calls. Repopulate the same
    // fastutil set after Java clears it, preserving every loaded lookup, including misses.
    @Redirect(
            method = "performSpawning",
            at = @At(value = "INVOKE", target = "Ljava/util/List;size()I", ordinal = 0),
            allow = 1)
    private static int opt$window(List<Player> players, World world, SpawnerConfig config) {
        int n = players.size();
        if (n != 1
                || players.getClass() != ObjectArrayList.class
                || world.getClass() != WorldClient.class
                || !(world.getChunkProvider() instanceof ChunkStreamer)
                || ELIGIBLE_CHUNKS_FOR_SPAWNING.getClass() != ObjectOpenHashSet.class
                || !ELIGIBLE_CHUNKS_FOR_SPAWNING.isEmpty()) return n;
        var center = new ChunkPos(players.get(0));
        int k = 0;
        for (int dx = -8; dx <= 8; ++dx)
            for (int dz = -8; dz <= 8; ++dz) {
                ChunkPos point = opt$window[k];
                if (point == null) opt$window[k] = point = new ChunkPos();
                if (world.isChunkLoaded(center.add(dx, dz, point))) ELIGIBLE_CHUNKS_FOR_SPAWNING.add(point);
                k++;
            }
        return 0;
    }
}
