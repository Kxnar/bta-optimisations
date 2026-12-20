package dev.kxnar.bta.mixin;

import dev.kxnar.bta.SaveBatch;
import net.minecraft.client.Minecraft;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.world.chunk.ChunkLoader;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=Minecraft.class, remap=false)
abstract class CloseMixin {
    @Shadow public WorldClient currentWorld;
    @Redirect(method="changeWorld(Lnet/minecraft/client/world/WorldClient;Ljava/lang/String;Lnet/minecraft/core/entity/player/Player;)V",
            at=@At(value="INVOKE",ordinal=0,target="Lnet/minecraft/client/world/WorldClient;saveWorldIndirectly(Lnet/minecraft/core/world/ProgressListener;)V"),allow=1)
    private void opt$finalSave(WorldClient world,net.minecraft.core.world.ProgressListener progress) {
        SaveBatch.finalSave(world,progress);
    }

    @Redirect(method="changeWorld(Lnet/minecraft/client/world/WorldClient;Ljava/lang/String;Lnet/minecraft/core/entity/player/Player;)V",
            at=@At(value="INVOKE", target="Lnet/minecraft/core/world/chunk/ChunkLoader;isSaving()Z"), allow=1)
    private boolean opt$drain(ChunkLoader loader) {
        return SaveBatch.await(currentWorld,loader);
    }
}
