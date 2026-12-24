package dev.kxnar.bta.audio;

import dev.kxnar.bta.cache.CacheFile;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.util.Arrays;
import paulscode.sound.ICodec;
import paulscode.sound.SoundBuffer;
import paulscode.sound.SoundSystemConfig;

/**
 * A sound that BTA loads completely before it plays it. If decoding takes long, the result is kept for the next
 * session. The decoder still opens the file itself, and we look at its content on the way.
 */
public final class PreloadedAudio {
    /** Sizes of a sound file in bytes. Short sounds are decoded fast enough, and long ones are music. */
    private static final int SMALLEST = 64 << 10, LARGEST = 2 << 20;
    /** Size of a decoded sound in bytes. */
    private static final int WORTH_KEEPING = 512 << 10;

    /** The sound that this thread is about to open. */
    private static final ThreadLocal<PreloadedAudio> OPENING = new ThreadLocal<>();

    /** The content of its file, if it is one that we keep. */
    private byte[] source;

    /** Opens a sound file for the decoder. */
    public static InputStream open(URLConnection conn) throws IOException {
        InputStream stream = conn.getInputStream();
        var load = OPENING.get();
        if (load == null
                || !conn.getURL().getProtocol().equals("file")
                || conn.getClass().getClassLoader() != null
                || !stream.markSupported()) return stream;
        long size = conn.getContentLengthLong();
        if (size < SMALLEST || size > LARGEST) return stream;
        stream.mark((int) size + 1);
        try {
            byte[] raw = stream.readNBytes((int) size + 1);
            if (raw.length == size && raw[0] == 'O' && raw[1] == 'g' && raw[2] == 'g' && raw[3] == 'S')
                load.source = raw;
        } finally {
            stream.reset();
        }
        return stream;
    }

    public boolean initialize(ICodec codec, URL url) {
        OPENING.set(this);
        try {
            return codec.initialize(url);
        } finally {
            OPENING.remove();
        }
    }

    public SoundBuffer load(ICodec codec) {
        if (source == null || codec.getAudioFormat() == null) return codec.readAll();
        String format = "jorbis1/" + codec.getAudioFormat() + "/" + SoundSystemConfig.getMaxFileSize() + "/"
                + SoundSystemConfig.getStreamingBufferSize();
        var cache = new CacheFile(CacheFile.Kind.SOUND, format, source);
        byte[] ready = cache.read();
        if (ready == null) {
            var sound = codec.readAll();
            if (sound != null && sound.audioData != null && sound.audioData.length >= WORTH_KEEPING)
                cache.writeAsync(sound.audioData);
            return sound;
        }
        if (Boolean.getBoolean("btaopt.audit")) {
            if (!Arrays.equals(ready, codec.readAll().audioData)) throw new AssertionError("cached PCM mismatch");
            System.out.println("AUDIT prepared PCM=" + ready.length);
        }
        return new SoundBuffer(ready, codec.getAudioFormat());
    }
}
