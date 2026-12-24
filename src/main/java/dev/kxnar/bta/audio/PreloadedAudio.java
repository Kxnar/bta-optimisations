package dev.kxnar.bta.audio;

import dev.kxnar.bta.cache.CacheFile;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.util.Arrays;
import net.fabricmc.loader.api.FabricLoader;
import paulscode.sound.ICodec;
import paulscode.sound.SoundBuffer;
import paulscode.sound.SoundSystemConfig;

/** Only a fresh whole-file preload can borrow PCM. Streaming and subsequent reads stay live. */
public final class PreloadedAudio {
    private static final ThreadLocal<PreloadedAudio> OPEN = new ThreadLocal<>();
    private byte[] source;

    public static InputStream open(URLConnection conn) throws IOException {
        InputStream stream = conn.getInputStream();
        var load = OPEN.get();
        if (load == null
                || !conn.getURL().getProtocol().equals("file")
                || conn.getClass().getClassLoader() != null
                || !stream.markSupported()) return stream;
        long size = conn.getContentLengthLong();
        if (size < 65536 || size > 2097152) return stream;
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
        OPEN.set(this);
        try {
            return codec.initialize(url);
        } finally {
            OPEN.remove();
        }
    }

    public SoundBuffer load(ICodec codec) {
        if (source == null || codec.getAudioFormat() == null) return codec.readAll();
        var format = codec.getAudioFormat();
        String version = "jorbis1/" + format + "/" + SoundSystemConfig.getMaxFileSize() + "/"
                + SoundSystemConfig.getStreamingBufferSize();
        var cache = new CacheFile(FabricLoader.getInstance().getGameDir(), true, version, source);
        byte[] ready = cache.read();
        if (ready == null) {
            var sound = codec.readAll();
            if (sound != null && sound.audioData != null && sound.audioData.length >= 524288)
                cache.writeAsync(sound.audioData);
            return sound;
        }
        if (Boolean.getBoolean("btaopt.audit")) {
            if (!Arrays.equals(ready, codec.readAll().audioData)) throw new AssertionError("cached PCM mismatch");
            System.out.println("AUDIT prepared PCM=" + ready.length);
        }
        return new SoundBuffer(ready, format);
    }
}
