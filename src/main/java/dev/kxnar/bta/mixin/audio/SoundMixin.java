package dev.kxnar.bta.mixin.audio;

import java.io.File;
import java.net.URI;
import net.minecraft.client.sound.SoundEntry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = SoundEntry.class, remap = false)
abstract class SoundMixin {
    @Unique
    private File opt$file;

    @Unique
    private URI opt$uri;

    // Keep File.exists() and URI.toURL() on every lookup. No stale misses or shared streams.
    @Redirect(method = "getURL", at = @At(value = "INVOKE", target = "Ljava/io/File;toURI()Ljava/net/URI;"), allow = 1)
    private synchronized URI opt$location(File file) {
        if (file.getClass() != File.class || !file.isAbsolute()) return file.toURI();
        if (file == opt$file && !file.isDirectory()) return opt$uri;
        URI result = file.toURI();
        if (!result.getPath().endsWith("/")) {
            opt$file = file;
            opt$uri = result;
        }
        return result;
    }
}
