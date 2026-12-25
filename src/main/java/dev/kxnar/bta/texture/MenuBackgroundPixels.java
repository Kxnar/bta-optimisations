package dev.kxnar.bta.texture;

import dev.kxnar.bta.cache.CacheFile;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.imageio.ImageIO;
import org.lwjgl.opengl.GL41;

/**
 * Zero-copy RGBA bridge between MenuBackgroundImageMixin and MenuBackgroundUploadMixin so 1024x512 menu
 * backgrounds go straight from memory/disk cache or STB native RGBA to glTexImage2D
 * without BufferedImage allocation, ARGB<->RGBA conversion, or synchronous disk writes.
 */
public final class MenuBackgroundPixels {
    public static final int WIDTH = 1024, HEIGHT = 512, BYTES = WIDTH * HEIGHT * 4;
    // Tiny 1-bit image (64 KiB) that reports 1024x512 to MainMenuBackground without allocating 2 MiB.
    public static final BufferedImage SENTINEL = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_BYTE_BINARY);
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");

    private static final Map<CacheFile.SourceKey, byte[]> MEM =
            Collections.synchronizedMap(new LinkedHashMap<>(8, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<CacheFile.SourceKey, byte[]> entry) {
                    return size() > 8;
                }
            });

    private static final ThreadLocal<State> STATE = new ThreadLocal<>();

    private static final class State {
        byte[] rgba;
        ByteBuffer direct;
        byte[] source;
        CacheFile.SourceKey memKey;
        CacheFile cache;
    }

    private MenuBackgroundPixels() {}

    public static void enter() {
        STATE.set(new State());
    }

    public static boolean active() {
        return STATE.get() != null;
    }

    public static byte[] getMem(CacheFile.SourceKey key) {
        return MEM.get(key);
    }

    public static void putMem(CacheFile.SourceKey key, byte[] rgba) {
        MEM.put(key, rgba);
    }

    public static void setCached(byte[] rgba, byte[] source) {
        State state = STATE.get();
        if (state != null) {
            state.rgba = rgba;
            state.source = source;
        }
    }

    public static void setDirect(ByteBuffer direct, byte[] source, CacheFile.SourceKey memKey, CacheFile cache) {
        State state = STATE.get();
        if (state != null) {
            state.direct = direct;
            state.source = source;
            state.memKey = memKey;
            state.cache = cache;
        } else {
            PngDecoder.freeRgba(direct);
        }
    }

    public static boolean stage(BufferedImage image, ByteBuffer dst) {
        if (image != SENTINEL) return false;
        State state = STATE.get();
        if (state == null) return false;
        if (state.direct != null) return true; // glTexImage2D will upload s.direct directly
        if (state.rgba != null && state.rgba.length == BYTES) {
            dst.clear();
            dst.put(state.rgba, 0, BYTES);
            dst.flip();
            return true;
        }
        return false;
    }

    public static void upload(
            int target,
            int level,
            int internalFormat,
            int width,
            int height,
            int border,
            int format,
            int type,
            ByteBuffer fallbackBuffer) {
        State state = STATE.get();
        if (state != null && state.direct != null) {
            ByteBuffer direct = state.direct;
            byte[] source = state.source;
            CacheFile.SourceKey memKey = state.memKey;
            CacheFile cache = state.cache;
            direct.position(0).limit(BYTES);
            GL41.glTexImage2D(target, level, internalFormat, width, height, border, format, type, direct);
            state.direct = null; // Until the upload succeeds exit() owns the native buffer.
            if (AUDIT) {
                try {
                    byte[] copy = new byte[BYTES];
                    direct.position(0);
                    direct.get(copy, 0, BYTES);
                    if (source != null) audit(source, copy);
                    if (memKey != null) MEM.put(memKey, copy);
                    if (cache != null) cache.writeAsync(copy);
                } finally {
                    PngDecoder.freeRgba(direct);
                }
                return;
            }
            // OpenGL has already consumed client memory from glTexImage2D. Offload the 2 MiB
            // copy, native free and disk write off the render thread.
            boolean queued = CacheFile.runAsync(() -> {
                try {
                    byte[] copy = new byte[BYTES];
                    direct.position(0);
                    direct.get(copy, 0, BYTES);
                    if (memKey != null) MEM.put(memKey, copy);
                    if (cache != null) cache.write(copy);
                } finally {
                    PngDecoder.freeRgba(direct);
                }
            });
            if (!queued) PngDecoder.freeRgba(direct);
            return;
        }
        if (AUDIT && state != null && state.rgba != null && state.source != null) audit(state.source, state.rgba);
        GL41.glTexImage2D(target, level, internalFormat, width, height, border, format, type, fallbackBuffer);
    }

    public static void exit() {
        State state = STATE.get();
        STATE.remove();
        if (state != null && state.direct != null) {
            PngDecoder.freeRgba(state.direct);
            state.direct = null;
        }
    }

    private static void audit(byte[] source, byte[] rgba) {
        try {
            var ref = ImageIO.read(new ByteArrayInputStream(source));
            if (ref == null || ref.getWidth() != WIDTH || ref.getHeight() != HEIGHT)
                throw new AssertionError("menu image mismatch");
            ByteBuffer expected = ByteBuffer.allocate(BYTES);
            PixelCopy.write(ref, expected);
            if (!Arrays.equals(rgba, expected.array())) throw new AssertionError("menu RGBA pixel mismatch");
            System.out.println("AUDIT prepared background");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
