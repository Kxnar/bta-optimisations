package dev.kxnar.bta.mixin;

import dev.kxnar.bta.ParticleList;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.List;
import net.minecraft.client.render.ParticleEngine;
import net.minecraft.client.render.particle.Particle;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ParticleEngine.class, remap = false)
abstract class ParticleMixin {
    @Shadow
    @Final
    private List<Particle>[] particles;

    @Redirect(
            method = "<init>",
            at = @At(value = "NEW", target = "it/unimi/dsi/fastutil/objects/ObjectArrayList"),
            allow = 1)
    private ObjectArrayList<Particle> opt$storage() {
        return new ParticleList<>();
    }

    @Inject(method = "tick", at = @At("RETURN"), allow = 1)
    private void opt$pack(CallbackInfo ci) {
        for (var layer : particles) if (layer instanceof ParticleList<?> list) list.compact();
    }
}
