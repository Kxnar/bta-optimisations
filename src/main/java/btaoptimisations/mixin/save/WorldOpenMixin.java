package btaoptimisations.mixin.save;

import btaoptimisations.save.WorldOpener;
import net.minecraft.client.Minecraft;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.world.Dimension;
import net.minecraft.core.world.save.DimensionData;
import net.minecraft.core.world.save.LevelData;
import net.minecraft.core.world.save.LevelStorage;
import net.minecraft.core.world.save.LevelStorageBase;
import net.minecraft.core.world.settings.WorldConfiguration;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Opens a world with {@link WorldOpener}, which reads its files and the first chunks at the same time. */
final class WorldOpenMixin {
    private WorldOpenMixin() {}

    @Mixin(value = Minecraft.class, remap = false)
    abstract static class Session {
        @Redirect(
                method = "startWorld",
                at = @At(value = "NEW", target = "net/minecraft/client/world/WorldClient"),
                allow = 1)
        private WorldClient opt$entry(
                Minecraft client, LevelStorage store, WorldConfiguration config, Dimension dimension) {
            return WorldOpener.open(client, store, config, dimension);
        }
    }

    @Mixin(value = LevelStorageBase.class, remap = false)
    abstract static class Metadata {
        @Inject(method = "getLevelData", at = @At("HEAD"), cancellable = true, allow = 1)
        private void opt$level(CallbackInfoReturnable<LevelData> cir) {
            var scope = WorldOpener.current(this);
            if (scope != null && scope.hasLevel()) cir.setReturnValue(scope.takeLevel());
        }

        @Inject(method = "getDimensionData", at = @At("HEAD"), cancellable = true, allow = 1)
        private void opt$dimension(Dimension key, CallbackInfoReturnable<DimensionData> cir) {
            var scope = WorldOpener.current(this);
            if (scope != null && scope.hasDimension(key)) cir.setReturnValue(scope.takeDimension());
        }
    }
}
