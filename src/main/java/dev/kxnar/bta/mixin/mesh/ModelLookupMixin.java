package dev.kxnar.bta.mixin.mesh;

import dev.kxnar.bta.mesh.CubeModels;
import dev.kxnar.bta.mesh.ModelLookup;
import dev.kxnar.bta.world.BlockCells;
import java.util.Arrays;
import net.minecraft.client.render.block.model.BlockModel;
import net.minecraft.client.render.block.model.BlockModelDispatcher;
import net.minecraft.core.block.Block;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Finds the model of a block in an array by the number of the block. BTA uses a hash map. */
@Mixin(value = BlockModelDispatcher.class, remap = false)
abstract class ModelLookupMixin implements ModelLookup {
    /** Created when needed, because BTA registers models before the fields of this class would be set. */
    @Unique
    private Block<?>[] opt$keys;

    @Unique
    private BlockModel<?>[] opt$models;

    @Unique
    private static final boolean opt$audit = Boolean.getBoolean("btaopt.audit");

    @Inject(method = "reload", at = @At("HEAD"), allow = 1)
    private void opt$clear(CallbackInfo ci) {
        CubeModels.invalidate();
        if (opt$keys != null) {
            Arrays.fill(opt$keys, null);
            Arrays.fill(opt$models, null);
        }
    }

    @Inject(
            method =
                    "addDispatch(Lnet/minecraft/core/block/Block;Lnet/minecraft/client/render/block/model/BlockModel;)V",
            at = @At("RETURN"),
            allow = 1)
    private void opt$registered(Block<?> key, BlockModel<?> model, CallbackInfo ci) {
        if (key == null || (key.id() & ~BlockCells.ID_MASK) != 0) return;
        if (opt$keys == null) {
            opt$keys = new Block<?>[BlockCells.ID_COUNT];
            opt$models = new BlockModel<?>[BlockCells.ID_COUNT];
        }
        opt$keys[key.id()] = key;
        opt$models[key.id()] = model;
    }

    public BlockModel<?> btaopt$model(Block<?> block) {
        var dispatcher = (BlockModelDispatcher) (Object) this;
        int id = block.id();
        if (opt$keys == null || (id & ~BlockCells.ID_MASK) != 0 || opt$keys[id] != block)
            return dispatcher.getDispatch(block);
        BlockModel<?> model = opt$models[id];
        if (opt$audit && model != dispatcher.getDispatch(block)) throw new AssertionError("stale model");
        return model;
    }
}
