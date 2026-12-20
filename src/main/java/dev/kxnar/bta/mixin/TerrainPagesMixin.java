package dev.kxnar.bta.mixin;

import dev.kxnar.bta.BaseTerrain;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

/** The pinned result exposes its arrays only at getSectionBlocks, and writes only at setBlock. */
@Mixin(value=ChunkGeneratorResult.class,remap=false)
abstract class TerrainPagesMixin implements BaseTerrain.Overlay {
    @Shadow @Final private short[][] sectionBlocksArray;
    @Unique private int opt$shared;

    public void btaopt$share() {
        for (int i=0;i<sectionBlocksArray.length;i++)
            if (sectionBlocksArray[i]!=null) opt$shared|=1<<i;
    }

    @Unique private void opt$detach(int section) {
        if (section>=0 && section<16 && (opt$shared & 1<<section)!=0) {
            sectionBlocksArray[section]=sectionBlocksArray[section].clone();
            opt$shared &= ~(1<<section);
        }
    }

    @Inject(method="setBlock",at=@At("HEAD"),allow=1)
    private void opt$write(int x,int y,int z,int id,CallbackInfo ci) {
        if (opt$shared!=0) opt$detach(y>>4);
    }

    @Inject(method="getSectionBlocks",at=@At("HEAD"),allow=1)
    private void opt$publish(int section,CallbackInfoReturnable<short[]> cir) {
        if (opt$shared!=0) opt$detach(section);
    }
}
