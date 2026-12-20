package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Requests;
import java.util.ArrayList;
import net.minecraft.core.world.chunk.provider.ChunkProviderThreaded;
import net.minecraft.core.world.pos.ChunkPos;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=ChunkProviderThreaded.ChunkGenThread.class, remap=false)
abstract class GeneratorMixin {
    @Shadow @Final @Mutable private ArrayList<ChunkPos> chunkQueueSet;

    @Inject(method="<init>", at=@At("RETURN"), allow=1)
    private void opt$index(CallbackInfo ci) {
        if (chunkQueueSet.getClass() == ArrayList.class && chunkQueueSet.isEmpty())
            chunkQueueSet = new Requests();
    }
}
