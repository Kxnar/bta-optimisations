package dev.kxnar.bta.mixin;

import dev.kxnar.bta.mesh.CompiledView;
import org.spongepowered.asm.mixin.*;
import org.useless.dragonfly.data.block.mojang.CompiledBlockModelMojangData;
import org.useless.dragonfly.models.block.mojang.StaticBlockModelMojang;

@Mixin(value=StaticBlockModelMojang.class, remap=false)
abstract class CompiledMixin implements CompiledView {
    @Shadow @Final protected CompiledBlockModelMojangData compiled;
    public CompiledBlockModelMojangData btaopt$compiled() { return compiled; }
}
