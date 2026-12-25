package btaoptimisations.mixin.audio;

import java.io.File;
import java.net.URI;
import net.minecraft.client.sound.SoundEntry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * BTA turns the path of a sound file into a URL each time it plays the sound. We remember the last one of each
 * sound. Whether the file still exists is checked every time, as before.
 */
@Mixin(value = SoundEntry.class, remap = false)
abstract class SoundFileUrlMixin {
    @Unique
    private File opt$file;

    @Unique
    private URI opt$uri;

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
