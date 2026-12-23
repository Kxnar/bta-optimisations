package dev.kxnar.bta.mixin;

import dev.kxnar.bta.site.Stock;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.data.ChunkUnsignedByteArray;
import net.minecraft.core.world.pos.ChunkSectionTilePosc;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A section that gets its first block, data or light takes the array from the {@link Stock}. */
@Mixin(value=ChunkSection.class,remap=false)
abstract class StockMixin {
    @Shadow public short[] blocks;
    @Shadow public ChunkUnsignedByteArray data;
    @Shadow public byte[] lightData;

    @Inject(method="setBlockId",at=@At("HEAD"),allow=1)
    private void opt$blocks(ChunkSectionTilePosc pos,int id,CallbackInfo ci) {
        if (blocks==null && id!=0 && pos.inBounds()) blocks=Stock.blocks(true);
    }

    @Inject(method="setData(Lnet/minecraft/core/world/pos/ChunkSectionTilePosc;I)V",at=@At("HEAD"),allow=1)
    private void opt$data(ChunkSectionTilePosc pos,int value,CallbackInfo ci) {
        if (data==null && blocks!=null && pos.inBounds()) data=Stock.data();
    }

    @Inject(method="setLightLevel",at=@At("HEAD"),allow=1)
    private void opt$light(LightLayer layer,ChunkSectionTilePosc pos,int value,CallbackInfo ci) {
        if (lightData==null && pos.inBounds()) lightData=Stock.page(true);
    }
}
