package dev.kxnar.bta.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kxnar.bta.mesh.*;
import net.minecraft.client.render.block.model.generic.BlockModelGeneric;
import net.minecraft.client.render.tessellator.TessellatorGeneral;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import net.minecraft.client.render.texture.stitcher.IconCoordinate;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.*;
import org.useless.dragonfly.data.block.mojang.CompiledBlockModelMojangData;
import org.useless.dragonfly.models.block.mojang.StaticBlockModelMojang;

@Mixin(value = StaticBlockModelMojang.class, remap = false)
abstract class CompiledMixin implements CompiledView {
    @Shadow
    @Final
    protected CompiledBlockModelMojangData compiled;
    // Any mesh thread may fill these. Each is published as one immutable value.
    @Unique
    private Baked<Section.Shape> opt$shape;

    @Unique
    private Models opt$models;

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

    public Section.Shape btaopt$shape(long epoch) {
        var known = opt$shape;
        if (known == null || known.epoch() != epoch) opt$shape = known = new Baked<>(epoch, Cubes.template(compiled));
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
            MixedEmitter m = MixedEmitter.current();
            if (m != null && m.draws(world, pos)) {
                long epoch = Cubes.epoch();
                var known = opt$models;
                if (known == null || known.epoch != epoch) {
                    var self = (StaticBlockModelMojang) (Object) this;
                    opt$models = known =
                            new Models(epoch, self.getClass() == StaticBlockModelMojang.class ? self : null, compiled);
                }
                int r = known.draw(m, source, terrain, world, pos, rx, ry, rz, x, y, z, lock, cull);
                if (r >= 0) return r != 0;
            }
        }
        return original.call(source, out, world, pos, rx, ry, rz, x, y, z, lock, cull, override);
    }
}
