package dev.kxnar.bta.mixin;

import com.mojang.nbt.NbtIo;
import com.mojang.nbt.tags.CompoundTag;
import java.io.*;
import dev.kxnar.bta.RegionInput;
import dev.kxnar.bta.NbtScratch;
import dev.kxnar.bta.LightPages;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import dev.kxnar.bta.NoiseWindow;
import dev.kxnar.bta.RegionReadAhead;
import net.minecraft.core.world.save.mcregion.RegionFileCache;
import net.minecraft.core.world.chunk.ChunkLoaderRegion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=ChunkLoaderRegion.class, remap=false)
abstract class ChunkReadMixin {
    @Redirect(method="loadChunk", at=@At(value="INVOKE", target=
        "Lnet/minecraft/core/world/save/mcregion/RegionFileCache;getChunkInputStream(Ljava/io/File;II)Ljava/io/DataInputStream;"), allow=1)
    private DataInputStream opt$forecast(File dir, int x, int z,World world,int cx,int cz) {
        DataInputStream actual = RegionFileCache.getChunkInputStream(dir,x,z);
        if (RegionReadAhead.ENABLED && Thread.currentThread() instanceof NoiseWindow.Demand demand) {
            RegionInput.Source source = actual instanceof RegionInput.Source zlib ? zlib : null;
            demand.btaopt$reads().advance(dir,x,z,source,source == null ? null : demand.btaopt$next());
        } else if (actual instanceof RegionInput.Source source) {
            dev.kxnar.bta.SpawnReads.forecast(world,dir,x,z,source);
        }
        return actual;
    }

    @Redirect(method="saveChunk", at=@At(value="INVOKE",target=
        "Lnet/minecraft/core/world/chunk/ChunkLoaderLegacy;storeChunkInCompound(Lnet/minecraft/core/world/chunk/Chunk;Lnet/minecraft/core/world/World;Lcom/mojang/nbt/tags/CompoundTag;)V"),allow=1)
    private void opt$store(Chunk chunk,World world,CompoundTag tag) {
        LightPages.store(chunk,world,tag);
    }

    @Redirect(method="saveChunk", at=@At(value="INVOKE", target=
        "Lcom/mojang/nbt/NbtIo;write(Lcom/mojang/nbt/tags/CompoundTag;Ljava/io/DataOutput;)V"), allow=1)
    private void opt$write(CompoundTag tag, DataOutput output) throws IOException {
        LightPages.write(tag,output);
    }

    @Redirect(method="saveChunk", at=@At(value="INVOKE", target=
        "Lnet/minecraft/core/world/save/mcregion/RegionFileCache;getSizeDelta(Ljava/io/File;II)I"), allow=1)
    private int opt$delta(File dir, int x, int z) {
        return dev.kxnar.bta.SaveBatch.delta(dir,x,z);
    }

    @Redirect(method="saveChunk", at=@At(value="INVOKE", target=
        "Lnet/minecraft/core/world/save/LevelData;setSizeOnDisk(J)V"), allow=1)
    private void opt$account(net.minecraft.core.world.save.LevelData data, long size) {
        dev.kxnar.bta.SaveBatch.account(data,size);
    }

    // The region code has already copied the compressed sector into a private byte array.
    // This call consumes the stream once, including on corrupt NBT. Close native zlib promptly.
    @Redirect(method="loadChunk", at=@At(value="INVOKE", target=
        "Lcom/mojang/nbt/NbtIo;read(Ljava/io/DataInput;)Lcom/mojang/nbt/tags/CompoundTag;"), allow=1)
    private CompoundTag opt$read(DataInput input) throws IOException {
        if (!(input instanceof DataInputStream source)) return NbtIo.read(input);
        try (source) {
            return source instanceof RegionInput.Source zlib ? zlib.readTag() : NbtScratch.read(source);
        }
    }
}
