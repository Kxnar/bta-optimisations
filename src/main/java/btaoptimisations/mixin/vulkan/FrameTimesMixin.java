package btaoptimisations.mixin.vulkan;

import btaoptimisations.vulkan.FrameTimes;
import net.minecraft.core.util.debug.Debug;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Times the sections of BTA's own profiler for the option vkProfile, with {@link FrameTimes}. */
@Mixin(value = Debug.class, remap = false)
abstract class FrameTimesMixin {
    @Shadow
    public static Debug.Profiler currentProfiler;

    @Inject(
            method = {"push", "pop"},
            at = @At("RETURN"))
    private static void opt$section(CallbackInfo ci) {
        FrameTimes.enter(((Name) currentProfiler).opt$name());
    }

    @Mixin(value = Debug.Profiler.class, remap = false)
    public interface Name {
        @Accessor("name")
        String opt$name();
    }
}
