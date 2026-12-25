package dev.kxnar.bta.mixin;

import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import dev.kxnar.bta.PreparedAudio;
import java.net.URL;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import paulscode.sound.*;
import paulscode.sound.codecs.CodecJOrbis;

@Mixin(value = net.betterthanadventure.sound.LibraryLWJGL3OpenAL.class, remap = false)
abstract class PreloadMixin {
    @Redirect(
            method = "loadSound(Lpaulscode/sound/FilenameURL;)Z",
            at = @At(value = "INVOKE", target = "Lpaulscode/sound/ICodec;initialize(Ljava/net/URL;)Z"),
            allow = 1)
    private boolean opt$init(ICodec codec, URL url, @Share("preload") LocalRef<PreparedAudio> shared) {
        if (codec.getClass() != CodecJOrbis.class) return codec.initialize(url);
        var load = new PreparedAudio();
        boolean valid = load.initialize(codec, url);
        if (valid) shared.set(load);
        return valid;
    }

    @Redirect(
            method = "loadSound(Lpaulscode/sound/FilenameURL;)Z",
            at = @At(value = "INVOKE", target = "Lpaulscode/sound/ICodec;readAll()Lpaulscode/sound/SoundBuffer;"),
            allow = 1)
    private SoundBuffer opt$decode(ICodec codec, @Share("preload") LocalRef<PreparedAudio> shared) {
        return shared.get() == null ? codec.readAll() : shared.get().load(codec);
    }
}
