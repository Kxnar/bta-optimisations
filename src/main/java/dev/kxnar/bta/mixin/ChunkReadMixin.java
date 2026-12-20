package dev.kxnar.bta.mixin;

import com.mojang.nbt.NbtIo;
import com.mojang.nbt.tags.CompoundTag;
import java.io.*;
import dev.kxnar.bta.RegionInput;
import net.minecraft.core.world.chunk.ChunkLoaderRegion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=ChunkLoaderRegion.class, remap=false)
abstract class ChunkReadMixin {
    // The region code has already copied the compressed sector into a private byte array.
    // This call consumes the stream once, including on corrupt NBT. Close native zlib promptly.
    @Redirect(method="loadChunk", at=@At(value="INVOKE", target=
        "Lcom/mojang/nbt/NbtIo;read(Ljava/io/DataInput;)Lcom/mojang/nbt/tags/CompoundTag;"), allow=1)
    private CompoundTag opt$read(DataInput input) throws IOException {
        if (!(input instanceof DataInputStream source)) return NbtIo.read(input);
        try (source) {
            return NbtIo.read(source instanceof RegionInput.Source zlib ? zlib.chunk() : source);
        }
    }
}
