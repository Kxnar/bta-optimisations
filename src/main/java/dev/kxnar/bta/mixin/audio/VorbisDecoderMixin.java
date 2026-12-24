package dev.kxnar.bta.mixin.audio;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import dev.kxnar.bta.audio.PcmPages;
import dev.kxnar.bta.audio.PreloadedAudio;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLConnection;
import javax.sound.sampled.AudioFormat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import paulscode.sound.SoundBuffer;
import paulscode.sound.SoundSystemConfig;
import paulscode.sound.codecs.CodecJOrbis;

/**
 * The Vorbis decoder of the sound library appends each decoded packet to one array, and copies all of it to do so.
 * That is slow for music. We collect the packets in {@link PcmPages} and join them once at the end. {@code
 * PacketBufferRewriter} also changes this class, see {@code PatchSelector.preApply}.
 */
@Mixin(value = CodecJOrbis.class, remap = false)
abstract class VorbisDecoderMixin {
    @Redirect(
            method = "openInputStream",
            at = @At(value = "INVOKE", target = "Ljava/net/URLConnection;getInputStream()Ljava/io/InputStream;"),
            allow = 1)
    private InputStream opt$source(URLConnection conn) throws IOException {
        return PreloadedAudio.open(conn);
    }

    @Shadow
    private AudioFormat audioFormat;

    @Shadow
    private byte[] readBytes() {
        throw new AssertionError();
    }

    @Shadow
    private boolean endOfStream(boolean set, boolean value) {
        throw new AssertionError();
    }

    @Unique
    private static final boolean opt$audit = Boolean.getBoolean("btaopt.audit");

    /** In place of appending. The method only looks at the result when it returns it, see below. */
    @Redirect(
            method = "readBytes",
            at = @At(value = "INVOKE", target = "Lpaulscode/sound/codecs/CodecJOrbis;appendByteArrays([B[B)[B"),
            allow = 1)
    private byte[] opt$append(byte[] prefix, byte[] packet, @Share("pcm") LocalRef<PcmPages> pages) {
        if (pages.get() == null) pages.set(new PcmPages());
        pages.get().add(packet);
        return null;
    }

    @ModifyReturnValue(method = "readBytes", at = @At("RETURN"), require = 4, allow = 4)
    private byte[] opt$page(byte[] original, @Share("pcm") LocalRef<PcmPages> pages) {
        return pages.get() == null ? original : pages.get().join();
    }

    @Inject(method = "readAll", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$collect(CallbackInfoReturnable<SoundBuffer> cir) {
        if (((Object) this).getClass() != CodecJOrbis.class) return;
        PcmPages pages = new PcmPages();
        pages.add(readBytes());
        while (!endOfStream(false, false)) {
            pages.add(readBytes());
            // The library checks this after each packet, also an empty one.
            if (pages.length() >= 0 && pages.length() >= SoundSystemConfig.getMaxFileSize()) break;
        }
        if (opt$audit && pages.length() >= 524288) System.out.println("AUDIT PCM bytes=" + pages.length());
        cir.setReturnValue(new SoundBuffer(pages.join(), audioFormat));
    }
}
