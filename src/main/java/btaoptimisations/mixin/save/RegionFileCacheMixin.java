package btaoptimisations.mixin.save;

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

/** Remembers the last region file. BTA puts its path together each time somebody asks for a chunk. */
@Mixin(value = RegionFileCache.class, remap = false)
abstract class RegionFileCacheMixin {
    @Shadow
    @Final
    private static Map<File, Reference<RegionFile>> cache;

    @Unique
    private static File opt$world;

    @Unique
    private static int opt$regionX, opt$regionZ;

    /** The same reference that BTA's map has, so that the file can still be closed when nobody uses it. */
    @Unique
    private static Reference<RegionFile> opt$last;

    /**
     * The last region file, if this chunk belongs into it. A region has 32 x 32 chunks: {@code x >> 5} divides by 32 and
     * says which region it is, and {@code x & 31} is the place in it.
     */
    @Unique
    private static RegionFile opt$lastIfItHas(File world, int x, int z) {
        if (world != opt$world || opt$regionX != x >> 5 || opt$regionZ != z >> 5 || opt$last == null) return null;
        return opt$last.get();
    }

    @Inject(method = "chunkExists", at = @At("HEAD"), cancellable = true, allow = 1)
    private static void opt$exists(File world, int x, int z, CallbackInfoReturnable<Boolean> cir) {
        RegionFile region = opt$lastIfItHas(world, x, z);
        if (region != null) cir.setReturnValue(region.chunkExists(x & 31, z & 31));
    }

    @Inject(method = "loadRegionFileFromCoords", at = @At("HEAD"), cancellable = true, allow = 1)
    private static void opt$recent(File world, int x, int z, CallbackInfoReturnable<RegionFile> cir) {
        RegionFile region = opt$lastIfItHas(world, x, z);
        if (region != null) cir.setReturnValue(region);
    }

    @Inject(method = "loadRegionFileFromCoords", at = @At("RETURN"), require = 2, allow = 2)
    private static void opt$remember(File world, int x, int z, CallbackInfoReturnable<RegionFile> cir) {
        if (world == null || world.getClass() != File.class) return;
        opt$world = world;
        opt$regionX = x >> 5;
        opt$regionZ = z >> 5;
        opt$last = cache.get(new File(new File(world, "region"), "r." + opt$regionX + "." + opt$regionZ + ".mcr"));
    }

    @Inject(method = "flushCache", at = @At("HEAD"), allow = 1)
    private static void opt$drop(CallbackInfo ci) {
        opt$world = null;
        opt$last = null;
    }
}
