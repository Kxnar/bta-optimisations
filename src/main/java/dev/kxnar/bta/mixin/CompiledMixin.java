package dev.kxnar.bta.mixin;

import dev.kxnar.bta.mesh.*;
import net.minecraft.client.render.block.model.generic.BlockModelGeneric;
import net.minecraft.client.render.tessellator.TessellatorGeneral;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import net.minecraft.client.render.texture.stitcher.IconCoordinate;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.useless.dragonfly.data.block.mojang.CompiledBlockModelMojangData;
import org.useless.dragonfly.models.block.mojang.StaticBlockModelMojang;

@Mixin(value=StaticBlockModelMojang.class, remap=false)
abstract class CompiledMixin implements CompiledView {
    @Shadow @Final protected CompiledBlockModelMojangData compiled;
    @Unique private long opt$epoch = Long.MIN_VALUE;
    @Unique private Section.Shape opt$shape;
    @Unique private long opt$fastEpoch = Long.MIN_VALUE;
    @Unique private MixedEmitter.FastModel opt$fastModel;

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

    @Inject(method="renderAttached", at=@At("HEAD"), cancellable=true, allow=1)
    private void opt$fastAttached(BlockModelGeneric<?> source, TessellatorGeneral out, WorldSource world,
                                  TilePosc pos, int rx, int ry, int rz, double x, double y, double z,
                                  boolean lock, boolean cull, IconCoordinate override,
                                  CallbackInfoReturnable<Boolean> cir) {
        if (!cull || (rx | ry | rz) != 0 || override != null || x != 0.0 || y != 0.0 || z != 0.0
                || !(out instanceof TessellatorTerrainImpl terrain)
                || ((Object)this).getClass() != StaticBlockModelMojang.class) return;
        MixedEmitter m = MixedEmitter.current();
        if (m == null) return;
        long ep = SectionJob.epoch();
        if (opt$fastEpoch != ep) {
            opt$fastModel = Cubes.fastModel(compiled);
            opt$fastEpoch = ep;
        }
        MixedEmitter.FastModel fm = opt$fastModel;
        if (fm == null) return;
        int r = m.tryEmitFastModel(source, fm, world, pos, terrain);
        if (r >= 0) cir.setReturnValue(r != 0);
    }
}
