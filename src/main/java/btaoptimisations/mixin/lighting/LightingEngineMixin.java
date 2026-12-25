package btaoptimisations.mixin.lighting;

import btaoptimisations.lighting.LiveLightingEngine;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.lighting.LightingEngineLegacy;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Our {@link LiveLightingEngine} for the world that is being played. */
@Mixin(value = World.class, remap = false)
abstract class LightingEngineMixin {
    @Redirect(
            method = "<init>",
            at = @At(value = "NEW", target = "net/minecraft/core/world/lighting/LightingEngineLegacy"),
            require = 1,
            allow = 1)
    private LightingEngineLegacy opt$lighting(World world) {
        return world.getClass() == WorldClient.class ? new LiveLightingEngine(world) : new LightingEngineLegacy(world);
    }
}
