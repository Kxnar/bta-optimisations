package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Columns;
import dev.kxnar.bta.BaseTerrain;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.chunk.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=Chunk.class, remap=false)
abstract class ColumnsMixin implements BaseTerrain.Slot {
    @Unique private BaseTerrain opt$job;
    public BaseTerrain btaopt$pending() { return opt$job; }
    public void btaopt$pending(BaseTerrain task) { opt$job = task; }

    @Shadow @Final protected ChunkSection[] sections;

    @Unique private boolean opt$ordinary() {
        if ((Object)this instanceof Chunk c && c.getClass() == Chunk.class) {
            for (ChunkSection section : sections) if (section.getClass() != ChunkSection.class) return false;
            return true;
        }
        return false;
    }

    @Inject(method="recalcHeightmapOnly", at=@At("HEAD"), cancellable=true, allow=1)
    private void opt$height(CallbackInfo ci) {
        if (!opt$ordinary()) return;
        Chunk c = (Chunk)(Object)this;
        c.averageBlockHeight = Columns.heights(sections, Blocks.lightBlock, c.heightMap);
        c.isModified = true;
        ci.cancel();
    }

    @Inject(method="recalcHeightmapAndLightmap", at=@At("HEAD"), cancellable=true, allow=1)
    private void opt$light(CallbackInfo ci) {
        if (!opt$ordinary()) return;
        Chunk c = (Chunk)(Object)this;
        c.recalcHeightmapOnly();
        if (!c.world.getWorldType().hasCeiling()) Columns.sky(sections, Blocks.lightBlock);
        c.isModified = true;
        ci.cancel();
    }
}
