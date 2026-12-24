package dev.kxnar.bta;

import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import javax.imageio.ImageIO;
import org.lwjgl.opengl.GL41;

/**
 * Zero-copy RGBA bridge between BackgroundMixin and MenuBgMixin so 1024x512 menu
 * backgrounds go straight from memory/disk cache or STB native RGBA to glTexImage2D
 * without BufferedImage allocation, ARGB<->RGBA conversion, or synchronous disk writes.
 */
public final class MenuPixels {
    public static final int WIDTH = 1024, HEIGHT = 512, BYTES = WIDTH * HEIGHT * 4;
    // Tiny 1-bit image (64 KiB) that reports 1024x512 to MainMenuBackground without allocating 2 MiB.
    public static final BufferedImage SENTINEL = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_BYTE_BINARY);
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");

    private static final Map<PreparedFile.SourceKey, byte[]> MEM =
            Collections.synchronizedMap(new LinkedHashMap<>(8, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<PreparedFile.SourceKey, byte[]> e) {
                    return size() > 8;
                }
            });

    private static final ThreadLocal<State> STATE = new ThreadLocal<>();

    private static final class State {
        byte[] rgba;
        ByteBuffer direct;
        byte[] source;
        PreparedFile.SourceKey memKey;
        PreparedFile cache;
    }

    private MenuPixels() {}

    public static void enter() {
        STATE.set(new State());
    }

    public static boolean active() {
        return STATE.get() != null;
    }

    public static byte[] getMem(PreparedFile.SourceKey key) {
        return MEM.get(key);
    }

    public static void putMem(PreparedFile.SourceKey key, byte[] rgba) {
        MEM.put(key, rgba);
    }

    public static void setCached(byte[] rgba, byte[] source) {
        State s = STATE.get();
        if (s != null) {
            s.rgba = rgba;
            s.source = source;
        }
    }

    public static void setDirect(ByteBuffer direct, byte[] source, PreparedFile.SourceKey memKey, PreparedFile cache) {
        State s = STATE.get();
        if (s != null) {
            s.direct = direct;
            s.source = source;
            s.memKey = memKey;
            s.cache = cache;
        } else {
            PngFast.freeRgba(direct);
        }
    }

    public static boolean stage(BufferedImage image, ByteBuffer dst) {
        if (image != SENTINEL) return false;
        State s = STATE.get();
        if (s == null) return false;
        if (s.direct != null) return true; // glTexImage2D will upload s.direct directly
        if (s.rgba != null && s.rgba.length == BYTES) {
            dst.clear();
            dst.put(s.rgba, 0, BYTES);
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
        State s = STATE.get();
        if (s != null && s.direct != null) {
            ByteBuffer direct = s.direct;
            byte[] source = s.source;
            PreparedFile.SourceKey memKey = s.memKey;
            PreparedFile cache = s.cache;
            direct.position(0).limit(BYTES);
            GL41.glTexImage2D(target, level, internalFormat, width, height, border, format, type, direct);
            s.direct = null; // Until the upload succeeds exit() owns the native buffer.
            if (AUDIT) {
                try {
                    byte[] copy = new byte[BYTES];
                    direct.position(0);
                    direct.get(copy, 0, BYTES);
                    if (source != null) audit(source, copy);
                    if (memKey != null) MEM.put(memKey, copy);
                    if (cache != null) cache.writeAsync(copy);
                } finally {
                    PngFast.freeRgba(direct);
                }
                return;
            }
            // OpenGL has already consumed client memory from glTexImage2D. Offload the 2 MiB
            // copy, native free and disk write off the render thread.
            boolean queued = PreparedFile.runAsync(() -> {
                try {
                    byte[] copy = new byte[BYTES];
                    direct.position(0);
                    direct.get(copy, 0, BYTES);
                    if (memKey != null) MEM.put(memKey, copy);
                    if (cache != null) cache.write(copy);
                } finally {
                    PngFast.freeRgba(direct);
                }
            });
            if (!queued) PngFast.freeRgba(direct);
            return;
        }
        if (AUDIT && s != null && s.rgba != null && s.source != null) audit(s.source, s.rgba);
        GL41.glTexImage2D(target, level, internalFormat, width, height, border, format, type, fallbackBuffer);
    }

    public static void exit() {
        State s = STATE.get();
        STATE.remove();
        if (s != null && s.direct != null) {
            PngFast.freeRgba(s.direct);
            s.direct = null;
        }
    }

    private static void audit(byte[] source, byte[] rgba) {
        try {
            var ref = ImageIO.read(new ByteArrayInputStream(source));
            if (ref == null || ref.getWidth() != WIDTH || ref.getHeight() != HEIGHT)
                throw new AssertionError("menu image mismatch");
            ByteBuffer expected = ByteBuffer.allocate(BYTES);
            Pixels.write(ref, expected);
            if (!Arrays.equals(rgba, expected.array())) throw new AssertionError("menu RGBA pixel mismatch");
            System.out.println("AUDIT prepared background");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
