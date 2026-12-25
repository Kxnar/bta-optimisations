package btaoptimisations.mixin.save;

import btaoptimisations.save.ChunkSnapshot;
import btaoptimisations.save.WorldCloser;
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

/**
 * Leaving a world without waiting for the disk. {@link WorldCloser} writes it in the background, and everything
 * that reads or changes saved worlds waits until it is done.
 */
final class BackgroundSaveMixin {
    private BackgroundSaveMixin() {}

    /** "Save and quit" in the pause menu. */
    @Mixin(value = ScreenPause.class, remap = false)
    abstract static class LeaveButton {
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

    /** Writes a chunk to memory instead of a file, while {@link WorldCloser#isCapturing}. */
    @Mixin(value = ChunkLoaderRegion.class, remap = false)
    abstract static class ChunkData {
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

    /** Writes such a chunk to its file later. */
    @Mixin(value = RegionFile.class, remap = false)
    abstract static class Region implements ChunkSnapshot.Region {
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

    /** Waits before reading a chunk. */
    @Mixin(value = RegionFileCache.class, remap = false)
    abstract static class ReadChunk {
        @Inject(method = "getChunkInputStream", at = @At("HEAD"), allow = 1)
        private static void opt$read(CallbackInfoReturnable<DataInputStream> cir) {
            WorldCloser.await();
        }
    }

    /** The files about the world and the player are written next to the old ones and then renamed. */
    @Mixin(value = LevelStorageBase.class, remap = false)
    abstract static class LevelFiles {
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

    /** Waits before worlds are listed, renamed or deleted. */
    @Mixin(value = SaveFormatBase.class, remap = false)
    abstract static class WorldList {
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

    /** Waits before the files are closed. */
    @Mixin(value = SaveFormat19135.class, remap = false)
    abstract static class CloseFiles {
        @Inject(method = "flushCache", at = @At("HEAD"), allow = 1)
        private void opt$flush(CallbackInfo ci) {
            WorldCloser.await();
        }
    }

    /** Waits before a world is opened, and at the end of the game. */
    @Mixin(value = Minecraft.class, remap = false)
    abstract static class OpenWorld {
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
