package dev.kxnar.bta.mixin;

import dev.kxnar.bta.StreamProvider;
import net.minecraft.client.world.WorldClient;
import net.minecraft.client.world.chunk.provider.ChunkProviderThreadedClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.ChunkLoader;
import net.minecraft.core.world.generate.chunk.ChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value = WorldClient.class, remap = false)
abstract class ProviderMixin {
    @Redirect(
            method = "createChunkProvider",
            at = @At(value = "NEW", target = "net/minecraft/client/world/chunk/provider/ChunkProviderThreadedClient"),
            allow = 1)
    private ChunkProviderThreadedClient opt$provider(World world, ChunkLoader storage, ChunkGenerator generator) {
        if (world.getClass() != WorldClient.class) return new ChunkProviderThreadedClient(world, storage, generator);
        return new StreamProvider(world, storage, generator);
    }
}
