package btaoptimisations.mixin.audio;

import btaoptimisations.audio.PreloadedAudio;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import java.net.URL;
import net.betterthanadventure.sound.LibraryLWJGL3OpenAL;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import paulscode.sound.ICodec;
import paulscode.sound.SoundBuffer;
import paulscode.sound.codecs.CodecJOrbis;

/**
 * Decodes a sound that BTA loads completely in our {@link PreloadedAudio}, instead of letting the sound library
 * read the file in small pieces.
 */
@Mixin(value = LibraryLWJGL3OpenAL.class, remap = false)
abstract class SoundPreloadMixin {
    @Redirect(
            method = "loadSound(Lpaulscode/sound/FilenameURL;)Z",
            at = @At(value = "INVOKE", target = "Lpaulscode/sound/ICodec;initialize(Ljava/net/URL;)Z"),
            allow = 1)
    private boolean opt$init(ICodec codec, URL url, @Share("preload") LocalRef<PreloadedAudio> shared) {
        if (codec.getClass() != CodecJOrbis.class) return codec.initialize(url);
        var load = new PreloadedAudio();
        boolean valid = load.initialize(codec, url);
        if (valid) shared.set(load);
        return valid;
    }

    @Redirect(
            method = "loadSound(Lpaulscode/sound/FilenameURL;)Z",
            at = @At(value = "INVOKE", target = "Lpaulscode/sound/ICodec;readAll()Lpaulscode/sound/SoundBuffer;"),
            allow = 1)
    private SoundBuffer opt$decode(ICodec codec, @Share("preload") LocalRef<PreloadedAudio> shared) {
        return shared.get() == null ? codec.readAll() : shared.get().load(codec);
    }
}
