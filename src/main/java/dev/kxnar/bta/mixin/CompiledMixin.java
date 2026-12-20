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

    public Section.Shape btaopt$shape(long epoch) {
        if (epoch != opt$epoch) {
            opt$shape = Cubes.template(compiled);
            opt$epoch = epoch;
        }
        return opt$shape;
    }

}
