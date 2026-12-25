package dev.kxnar.bta.mixin.save;

import dev.kxnar.bta.save.ChunkSaveBatch;
import java.io.File;
import java.lang.ref.Reference;
import java.util.Map;
import net.minecraft.core.world.save.mcregion.RegionFile;
import net.minecraft.core.world.save.mcregion.RegionFileCache;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = RegionFileCache.class, remap = false)
abstract class RegionCacheMixin {
    @Shadow
    @Final
    private static Map<File, Reference<RegionFile>> cache;

    @Unique
    private static File opt$world;

    @Unique
    private static int opt$rx, opt$rz;

    @Unique
    private static Reference<RegionFile> opt$last;

    @Inject(method = "<clinit>", at = @At("RETURN"), allow = 1)
    private static void opt$size(CallbackInfo ci) {
        ChunkSaveBatch.registerCache(cache);
    }

    // A live reference already held by the original cache needs no path
    // construction or second lookup. All misses still check the file on disk.
    @Inject(method = "chunkExists", at = @At("HEAD"), cancellable = true, allow = 1)
    private static void opt$exists(File world, int x, int z, CallbackInfoReturnable<Boolean> cir) {
        if (world == opt$world && opt$rx == x >> 5 && opt$rz == z >> 5 && opt$last != null) {
            RegionFile region = opt$last.get();
            if (region != null) cir.setReturnValue(region.chunkExists(x & 31, z & 31));
        }
    }

    // Both methods run under RegionFileCache's monitor. Share its soft reference,
    // never a second strong reference that could keep a file open.
    @Inject(method = "loadRegionFileFromCoords", at = @At("HEAD"), cancellable = true, allow = 1)
    private static void opt$recent(File world, int x, int z, CallbackInfoReturnable<RegionFile> cir) {
        if (world == opt$world && opt$rx == x >> 5 && opt$rz == z >> 5 && opt$last != null) {
            RegionFile loaded = opt$last.get();
            if (loaded != null) cir.setReturnValue(loaded);
        }
    }

    @Inject(method = "loadRegionFileFromCoords", at = @At("RETURN"), require = 2, allow = 2)
    private static void opt$remember(File world, int x, int z, CallbackInfoReturnable<RegionFile> cir) {
        if (world == null || world.getClass() != File.class) return;
        opt$world = world;
        opt$rx = x >> 5;
        opt$rz = z >> 5;
        opt$last = cache.get(new File(new File(world, "region"), "r." + opt$rx + "." + opt$rz + ".mcr"));
    }

    @Inject(method = "flushCache", at = @At("HEAD"), allow = 1)
    private static void opt$drop(CallbackInfo ci) {
        opt$world = null;
        opt$last = null;
    }
}
