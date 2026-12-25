package dev.kxnar.bta.mixin.world;

import dev.kxnar.bta.world.ChunkStreamer;
import net.minecraft.client.world.WorldClient;
import net.minecraft.client.world.chunk.provider.ChunkProviderThreadedClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.ChunkLoader;
import net.minecraft.core.world.generate.chunk.ChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = WorldClient.class, remap = false)
abstract class ChunkProviderMixin {
    @Redirect(
            method = "createChunkProvider",
            at = @At(value = "NEW", target = "net/minecraft/client/world/chunk/provider/ChunkProviderThreadedClient"),
            allow = 1)
    private ChunkProviderThreadedClient opt$provider(World world, ChunkLoader storage, ChunkGenerator generator) {
        if (world.getClass() != WorldClient.class) return new ChunkProviderThreadedClient(world, storage, generator);
        return new ChunkStreamer(world, storage, generator);
    }
}
