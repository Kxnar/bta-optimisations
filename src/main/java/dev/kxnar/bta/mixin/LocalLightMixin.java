package dev.kxnar.bta.mixin;

import dev.kxnar.bta.LocalLighting;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.lighting.LightingEngineLegacy;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value = World.class, remap = false)
abstract class LocalLightMixin {
    @Redirect(
            method = "<init>",
            at = @At(value = "NEW", target = "net/minecraft/core/world/lighting/LightingEngineLegacy"),
            require = 1,
            allow = 1)
    private LightingEngineLegacy opt$lighting(World world) {
        return world.getClass() == WorldClient.class ? new LocalLighting(world) : new LightingEngineLegacy(world);
    }
}
