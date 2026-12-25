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

/**
 * Block models made of boxes. The parts that are the same for each block of a kind are worked out once: {@link
 * CubeModels} for whole cubes, {@link RotatedModels} for everything else. Several mesh threads may do that at the
 * same time, which gives the same result.
 */
@Mixin(value = StaticBlockModelMojang.class, remap = false)
abstract class CompiledModelMixin implements CompiledModelView {
    @Shadow
    @Final
    protected CompiledBlockModelMojangData compiled;

    @Unique
    private BakedModelCache<PaddedSection.Shape> opt$shape;

    @Unique
    private RotatedModels opt$models;

    /** Whether a neighbour can hide each of the faces: 1 for yes, -1 for no, 0 if not worked out yet. */
    @Unique
    private int opt$cullable;

    public boolean btaopt$cullable() {
        if (opt$cullable == 0) {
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
                int drawn = known.draw(builder, source, terrain, world, pos, rx, ry, rz, x, y, z, lock, cull);
                if (drawn >= 0) return drawn != 0;
            }
        }
        return original.call(source, out, world, pos, rx, ry, rz, x, y, z, lock, cull, override);
    }
}
