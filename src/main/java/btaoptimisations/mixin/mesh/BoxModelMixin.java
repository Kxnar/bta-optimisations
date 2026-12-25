package btaoptimisations.mixin.mesh;

import btaoptimisations.mesh.BlockFacts;
import btaoptimisations.mesh.BoxDrawer;
import btaoptimisations.mesh.BoxModel;
import btaoptimisations.mesh.RotatedModels;
import btaoptimisations.startup.Audit;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.function.BooleanSupplier;
import net.minecraft.client.render.block.model.generic.BlockModelGeneric;
import net.minecraft.client.render.tessellator.TessellatorGeneral;
import net.minecraft.client.render.texture.stitcher.IconCoordinate;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.useless.dragonfly.data.block.mojang.CompiledBlockModelMojangData;
import org.useless.dragonfly.models.block.mojang.StaticBlockModelMojang;

/** Draws block models made of boxes with our {@link BoxDrawer} while a section is being built. */
@Mixin(value = StaticBlockModelMojang.class, remap = false)
abstract class BoxModelMixin implements BoxModel {
    @Shadow
    @Final
    protected CompiledBlockModelMojangData compiled;

    @Unique
    private RotatedModels opt$rotated;

    public CompiledBlockModelMojangData btaopt$data() {
        return compiled;
    }

    /** Several threads may do this at the same time. They get equal results. */
    @Unique
    private RotatedModels opt$rotated() {
        var models = opt$rotated;
        if (models == null || models.version != BlockFacts.modelVersion())
            opt$rotated = models = new RotatedModels((StaticBlockModelMojang) (Object) this);
        return models;
    }

    @WrapMethod(method = "renderAttached")
    private boolean opt$render(
            BlockModelGeneric<?> source,
            TessellatorGeneral out,
            WorldSource world,
            TilePosc pos,
            int turnsX,
            int turnsY,
            int turnsZ,
            double offsetX,
            double offsetY,
            double offsetZ,
            boolean keepsTexture,
            boolean hidesFaces,
            IconCoordinate otherTexture,
            Operation<Boolean> original) {
        var drawer = otherTexture == null ? BoxDrawer.forBlock(out, world, pos) : null;
        var model = drawer == null ? null : opt$rotated().get(turnsX, turnsY, turnsZ, keepsTexture);
        if (model != null && !Audit.ON) return drawer.draw(source, model, pos, offsetX, offsetY, offsetZ, hidesFaces);
        BooleanSupplier game = () -> original.call(
                source,
                out,
                world,
                pos,
                turnsX,
                turnsY,
                turnsZ,
                offsetX,
                offsetY,
                offsetZ,
                keepsTexture,
                hidesFaces,
                otherTexture);
        return model == null
                ? game.getAsBoolean()
                : drawer.drawAndCompare(source, model, pos, offsetX, offsetY, offsetZ, hidesFaces, game);
    }
}
