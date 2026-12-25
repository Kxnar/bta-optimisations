package btaoptimisations.mixin.world;

import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import java.util.Set;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.NextTickListEntry;
import net.minecraft.core.world.World;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The blocks that are waiting for their tick, such as flowing water. Java's set makes an object for each, puts
 * neighbouring blocks into the same place, and pauses the game to grow. This one has an array that is large enough.
 */
@Mixin(value = World.class, remap = false)
abstract class ScheduledTicksMixin {
    @Shadow
    @Final
    @Mutable
    private Set<NextTickListEntry> tickNextTickSet;

    @Inject(
            method =
                    "<init>(Lnet/minecraft/core/world/Dimension;Lnet/minecraft/core/world/save/LevelStorage;Lnet/minecraft/core/world/settings/WorldConfiguration;Lnet/minecraft/core/world/save/LevelData;Lnet/minecraft/core/world/save/DimensionData;)V",
            at = @At("RETURN"),
            allow = 1)
    private void opt$useLargeSet(CallbackInfo ci) {
        if (((Object) this).getClass() == WorldClient.class && tickNextTickSet.isEmpty())
            tickNextTickSet = new ObjectOpenHashSet<>(16384);
    }
}
