package btaoptimisations.audio;

import btaoptimisations.cache.CacheFile;
import btaoptimisations.startup.Audit;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.util.Arrays;
import paulscode.sound.ICodec;
import paulscode.sound.SoundBuffer;
import paulscode.sound.SoundSystemConfig;

/**
 * Keeps decoded sounds for the next session if decoding takes long. Only for sounds that BTA decodes completely before it
 * plays them.
 */
public final class PreloadedAudio {
    /** In bytes. Smaller files are decoded fast enough, and larger ones are music. */
    private static final int MIN_FILE_SIZE = 64 << 10, MAX_FILE_SIZE = 2 << 20;
    /** In bytes. */
    private static final int MIN_DECODED_SIZE = 512 << 10;

    /** The sound that this thread is about to open. */
    private static final ThreadLocal<PreloadedAudio> OPENING = new ThreadLocal<>();

    /** The content of the file, or null if this sound is not worth keeping. */
    private byte[] source;

    /** To be called in place of {@code conn.getInputStream()} in the decoder. Reads the file and then rewinds it. */
    public static InputStream open(URLConnection conn) throws IOException {
        InputStream stream = conn.getInputStream();
        var load = OPENING.get();
        if (load == null
                || !conn.getURL().getProtocol().equals("file")
                || conn.getClass().getClassLoader() != null
                || !stream.markSupported()) return stream;
        long size = conn.getContentLengthLong();
        if (size < MIN_FILE_SIZE || size > MAX_FILE_SIZE) return stream;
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
            if (sound != null && sound.audioData != null && sound.audioData.length >= MIN_DECODED_SIZE)
                cache.writeAsync(sound.audioData);
            return sound;
        }
        if (Audit.ON) Audit.check("saved sounds", Arrays.equals(ready, codec.readAll().audioData));
        return new SoundBuffer(ready, codec.getAudioFormat());
    }
}
