package btaoptimisations.mixin.entity;

import btaoptimisations.entity.ParticleList;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.List;
import net.minecraft.client.render.ParticleEngine;
import net.minecraft.client.render.particle.Particle;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** {@link ParticleList} for the particles, from which BTA removes one at a time. */
@Mixin(value = ParticleEngine.class, remap = false)
abstract class ParticleListMixin {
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
