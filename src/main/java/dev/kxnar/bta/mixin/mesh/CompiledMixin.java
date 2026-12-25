package dev.kxnar.bta.mixin.mesh;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.mesh.BakedModelCache;
import dev.kxnar.bta.mesh.CompiledModelView;
import dev.kxnar.bta.mesh.CubeModels;
import dev.kxnar.bta.mesh.PaddedSection;
import dev.kxnar.bta.mesh.RotatedModels;
import dev.kxnar.bta.mesh.SectionQuadBuilder;
import net.minecraft.client.render.block.model.generic.BlockModelGeneric;
import net.minecraft.client.render.tessellator.TessellatorGeneral;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import net.minecraft.client.render.texture.stitcher.IconCoordinate;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.useless.dragonfly.data.block.mojang.CompiledBlockModelMojangData;
import org.useless.dragonfly.models.block.mojang.StaticBlockModelMojang;

@Mixin(value = StaticBlockModelMojang.class, remap = false)
abstract class CompiledMixin implements CompiledModelView {
    @Shadow
    @Final
    protected CompiledBlockModelMojangData compiled;
    // Any mesh thread may fill these. Each is published as one immutable value.
    @Unique
    private BakedModelCache<PaddedSection.Shape> opt$shape;

    @Unique
    private RotatedModels opt$models;

    @Unique
    private int opt$cullable;

    public boolean btaopt$cullable() {
        if (opt$cullable == 0) {
            // Compiled geometry belongs to this model instance. A pack reload
            // replaces the instance. The atlas can change UVs independently.
            int result = 1;
            for (var part : compiled.elements)
                for (int face = 0; face < part.faces; face++) if (part.cullfaces[face] == null) result = -1;
            opt$cullable = result;
        }
        return opt$cullable > 0;
    }

    public PaddedSection.Shape btaopt$shape(long epoch) {
        var known = opt$shape;
        if (known == null || known.epoch() != epoch)
            opt$shape = known = new BakedModelCache<>(epoch, CubeModels.template(compiled));
        return known.value();
    }

    @WrapMethod(method = "renderAttached")
    private boolean opt$fastAttached(
            BlockModelGeneric<?> source,
            TessellatorGeneral out,
            WorldSource world,
            TilePosc pos,
            int rx,
            int ry,
            int rz,
            double x,
            double y,
            double z,
            boolean lock,
            boolean cull,
            IconCoordinate override,
            Operation<Boolean> original) {
        if (override == null && out instanceof TessellatorTerrainImpl terrain) {
            SectionQuadBuilder builder = SectionQuadBuilder.current();
            if (builder != null && builder.draws(world, pos)) {
                long epoch = CubeModels.epoch();
                var known = opt$models;
                if (known == null || known.epoch != epoch) {
                    var self = (StaticBlockModelMojang) (Object) this;
                    opt$models = known = new RotatedModels(
                            epoch, self.getClass() == StaticBlockModelMojang.class ? self : null, compiled);
                }
                int r = known.draw(builder, source, terrain, world, pos, rx, ry, rz, x, y, z, lock, cull);
                if (r >= 0) return r != 0;
            }
        }
        return original.call(source, out, world, pos, rx, ry, rz, x, y, z, lock, cull, override);
    }
}
