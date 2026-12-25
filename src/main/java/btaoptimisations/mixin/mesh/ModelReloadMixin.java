package btaoptimisations.mixin.mesh;

import btaoptimisations.mesh.BlockFacts;
import net.minecraft.client.render.block.model.BlockModelDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Our mesh builder keeps facts about blocks and their models, which must go when BTA loads its models again. */
@Mixin(value = BlockModelDispatcher.class, remap = false)
abstract class ModelReloadMixin {
    @Inject(method = "reload", at = @At("HEAD"), allow = 1)
    private void opt$beforeReload(CallbackInfo ci) {
        BlockFacts.forgetAll();
    }

    /** Also when a mod adds a model later. */
    @Inject(
            method =
                    "addDispatch(Lnet/minecraft/core/block/Block;Lnet/minecraft/client/render/block/model/BlockModel;)V",
            at = @At("HEAD"),
            allow = 1)
    private void opt$beforeNewModel(CallbackInfo ci) {
        BlockFacts.forgetAll();
    }
}
