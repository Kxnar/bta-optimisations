package dev.kxnar.bta.mixin.save;

import dev.kxnar.bta.save.ChunkSnapshot;
import dev.kxnar.bta.save.WorldCloser;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScreenPause;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.world.chunk.ChunkLoaderRegion;
import net.minecraft.core.world.save.LevelData;
import net.minecraft.core.world.save.LevelStorageBase;
import net.minecraft.core.world.save.SaveFormatBase;
import net.minecraft.core.world.save.mcregion.RegionFile;
import net.minecraft.core.world.save.mcregion.RegionFileCache;
import net.minecraft.core.world.save.mcregion.SaveFormat19135;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

abstract class FinalSaveMixin {
    @Mixin(value = ScreenPause.class, remap = false)
    abstract static class Pause {
        @Redirect(
                method = "buttonClicked",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/client/Minecraft;changeWorld(Lnet/minecraft/client/world/WorldClient;)V"),
                allow = 1)
        private void opt$leave(Minecraft minecraft, WorldClient destination) {
            if (destination != null || minecraft.isMultiplayerWorld()) minecraft.changeWorld(destination);
            else WorldCloser.leave(minecraft.currentWorld, () -> minecraft.changeWorld(null));
        }
    }

    @Mixin(value = ChunkLoaderRegion.class, remap = false)
    abstract static class Frame {
        @Redirect(
                method = "saveChunk",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/save/LevelData;getSizeOnDisk()J"),
                allow = 1)
        private long opt$size(LevelData level) {
            return WorldCloser.isCapturing() ? 0L : level.getSizeOnDisk();
        }

        @Redirect(
                method = "saveChunk",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/core/world/save/mcregion/RegionFileCache;getChunkOutputStream(Ljava/io/File;II)Ljava/io/DataOutputStream;"),
                allow = 1)
        private DataOutputStream opt$frame(File dir, int x, int z) {
            return WorldCloser.openChunk(dir, x, z);
        }
    }

    @Mixin(value = RegionFile.class, remap = false)
    abstract static class Receipt implements ChunkSnapshot.Region {
        @Shadow
        protected abstract void write(int x, int z, byte[] data, int size);

        public void btaopt$write(int x, int z, byte[] compressed) {
            write(x, z, compressed, compressed.length);
        }

        @Inject(method = "setChunkTimestamp", at = @At("RETURN"), allow = 1)
        private void opt$commit(int x, int z, int stamp, CallbackInfo ci) {
            ChunkSnapshot.wroteTimestamp(x, z);
        }
    }

    @Mixin(value = RegionFileCache.class, remap = false)
    abstract static class Read {
        @Inject(method = "getChunkInputStream", at = @At("HEAD"), allow = 1)
        private static void opt$read(CallbackInfoReturnable<DataInputStream> cir) {
            WorldCloser.await();
        }
    }

    @Mixin(value = LevelStorageBase.class, remap = false)
    abstract static class Lock {
        @Redirect(
                method = {"saveLevelDataAndPlayerData", "saveDimensionDataRaw"},
                at = @At(value = "INVOKE", target = "Ljava/io/File;renameTo(Ljava/io/File;)Z", ordinal = 1),
                require = 2,
                allow = 2)
        private boolean opt$metadata(File from, File to) {
            return WorldCloser.rename(from, to);
        }

        @Redirect(
                method = "save",
                at = @At(value = "INVOKE", target = "Ljava/io/File;renameTo(Ljava/io/File;)Z"),
                allow = 1)
        private boolean opt$player(File from, File to) {
            return WorldCloser.rename(from, to);
        }

        @Inject(method = "lockSession", at = @At("HEAD"), allow = 1)
        private void opt$lock(CallbackInfo ci) {
            WorldCloser.await();
        }
    }

    @Mixin(value = SaveFormatBase.class, remap = false)
    abstract static class Delete {
        @Inject(
                method = {"deleteSave", "renameWorld"},
                at = @At("HEAD"),
                require = 2,
                allow = 2)
        private void opt$modify(CallbackInfo ci) {
            WorldCloser.await();
        }

        @Inject(
                method = {"getLevelDataRaw", "getDimensionDataRaw", "getSaveFileList"},
                at = @At("HEAD"),
                require = 3,
                allow = 3)
        private void opt$metadataRead(CallbackInfoReturnable<?> cir) {
            WorldCloser.await();
        }
    }

    @Mixin(value = SaveFormat19135.class, remap = false)
    abstract static class Flush {
        @Inject(method = "flushCache", at = @At("HEAD"), allow = 1)
        private void opt$flush(CallbackInfo ci) {
            WorldCloser.await();
        }
    }

    @Mixin(value = Minecraft.class, remap = false)
    abstract static class Client {
        @Inject(
                method = {"startWorld", "createAndStartWorld", "usePortal"},
                at = @At("HEAD"),
                require = 3,
                allow = 3)
        private void opt$open(CallbackInfo ci) {
            WorldCloser.await();
        }

        @Inject(method = "shutdownMinecraftApplet", at = @At("HEAD"), allow = 1)
        private void opt$exit(CallbackInfo ci) {
            try {
                WorldCloser.await();
            } catch (IllegalStateException failed) {
                failed.printStackTrace();
            }
        }
    }
}
