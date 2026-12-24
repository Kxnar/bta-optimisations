package dev.kxnar.bta.mixin;

import dev.kxnar.bta.WorldEntry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.world.Dimension;
import net.minecraft.core.world.save.*;
import net.minecraft.core.world.settings.WorldConfiguration;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

abstract class EntryMixin {
    @Mixin(value = Minecraft.class, remap = false)
    abstract static class Session {
        @Redirect(
                method = "startWorld",
                at = @At(value = "NEW", target = "net/minecraft/client/world/WorldClient"),
                allow = 1)
        private WorldClient opt$entry(
                Minecraft client, LevelStorage store, WorldConfiguration config, Dimension dimension) {
            return WorldEntry.open(client, store, config, dimension);
        }
    }

    @Mixin(value = LevelStorageBase.class, remap = false)
    abstract static class Metadata {
        @Inject(method = "getLevelData", at = @At("HEAD"), cancellable = true, allow = 1)
        private void opt$level(CallbackInfoReturnable<LevelData> cir) {
            var scope = WorldEntry.current(this);
            if (scope != null && scope.needsLevel()) cir.setReturnValue(scope.level());
        }

        @Inject(method = "getDimensionData", at = @At("HEAD"), cancellable = true, allow = 1)
        private void opt$dimension(Dimension key, CallbackInfoReturnable<DimensionData> cir) {
            var scope = WorldEntry.current(this);
            if (scope != null && scope.needsDimension(key)) cir.setReturnValue(scope.dimension());
        }
    }
}
