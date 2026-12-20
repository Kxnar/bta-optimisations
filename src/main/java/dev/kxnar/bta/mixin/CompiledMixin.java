package dev.kxnar.bta.mixin;

import dev.kxnar.bta.mesh.*;
import org.spongepowered.asm.mixin.*;
import org.useless.dragonfly.data.block.mojang.CompiledBlockModelMojangData;
import org.useless.dragonfly.models.block.mojang.StaticBlockModelMojang;

@Mixin(value=StaticBlockModelMojang.class, remap=false)
abstract class CompiledMixin implements CompiledView {
    @Shadow @Final protected CompiledBlockModelMojangData compiled;
    @Unique private long opt$epoch = Long.MIN_VALUE;
    @Unique private Section.Shape opt$shape;

    @Unique private int opt$cullable;

    public boolean btaopt$cullable() {
        if (opt$cullable==0) {
            // Compiled geometry belongs to this model instance. A pack reload
            // replaces the instance. The atlas can change UVs independently.
            opt$cullable=-1;
            for (var part:compiled.elements)
                for (int face=0;face<part.faces;face++)
                    if (part.cullfaces[face]==null) return false;
            opt$cullable=1;
        }
        return opt$cullable>0;
    }

    public Section.Shape btaopt$shape(long epoch) {
        if (epoch != opt$epoch) {
            opt$shape = Cubes.template(compiled);
            opt$epoch = epoch;
        }
        return opt$shape;
    }

}
