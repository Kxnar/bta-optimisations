package dev.kxnar.bta.mixin;

import java.io.*;
import net.minecraft.core.world.save.mcregion.RegionFile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=RegionFile.class, remap=false)
abstract class RegionMixin {
    // Batch the many tiny NBT primitive writes before entering native zlib.
    // The existing deflater still owns framing, compression level, close and publication.
    @Redirect(method="getChunkDataOutputStream", at=@At(value="NEW",
            target="(Ljava/io/OutputStream;)Ljava/io/DataOutputStream;"), allow=1)
    private DataOutputStream opt$buffer(OutputStream compressor) {
        return new DataOutputStream(new BufferedOutputStream(compressor, 8192));
    }
}
