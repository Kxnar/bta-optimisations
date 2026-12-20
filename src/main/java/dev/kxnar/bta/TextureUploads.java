package dev.kxnar.bta;

import java.nio.ByteBuffer;
import java.util.HashMap;
import org.lwjgl.opengl.GL41;

/** Render-thread cache scoped to one atlas layout. The lightmap is a separate texture. */
public final class TextureUploads {
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_RECORDS = 4096;
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private static final HashMap<Rect, ByteBuffer> atlas = new HashMap<>();
    private static ByteBuffer light;
    private static int lightId, bytes;
    private static long avoided;

    private record Rect(int id, int level, int x, int y, int width, int height) {
        boolean overlaps(Rect other) {
            return id == other.id && level == other.level && x < other.x + other.width
                    && other.x < x + width && y < other.y + other.height && other.y < y + height;
        }
    }

    private TextureUploads() {}

    public static void reset() {
        atlas.clear();
        bytes = lightId = 0;
        light = null;
    }

    public static void submit(int id, boolean lightmap, int target, int level, int x, int y,
                              int width, int height, int format, int type, ByteBuffer pixels) {
        int length = pixels.remaining();
        if (id <= 0 || target != GL41.GL_TEXTURE_2D || type != GL41.GL_UNSIGNED_BYTE
                || format != GL41.GL_RGBA || length == 0 || length != (long)width * height * 4
                || length > MAX_BYTES) {
            reset();
            GL41.glTexSubImage2D(target, level, x, y, width, height, format, type, pixels);
            return;
        }
        Rect key = lightmap ? null : new Rect(id, level, x, y, width, height);
        ByteBuffer old = lightmap ? (id == lightId ? light : null) : atlas.get(key);
        if (old != null && old.mismatch(pixels) < 0) {
            if (AUDIT && ++avoided % 4096 == 0) System.out.println("AUDIT identical uploads=" + avoided);
            return;
        }
        GL41.glTexSubImage2D(target, level, x, y, width, height, format, type, pixels);
        if (old == null || old.capacity() != length) {
            old = ByteBuffer.allocate(length);
            if (lightmap) {
                lightId = id;
                light = old;
            } else {
                if (bytes + length > MAX_BYTES || atlas.size() >= MAX_RECORDS) {
                    atlas.clear();
                    bytes = 0;
                }
                // Newly encountered rectangles can overwrite older data at the same mip.
                // Maintain disjoint cached areas so steady-state hits need just one lookup.
                var entries = atlas.entrySet().iterator();
                while (entries.hasNext()) {
                    var entry = entries.next();
                    if (key.overlaps(entry.getKey())) {
                        bytes -= entry.getValue().capacity();
                        entries.remove();
                    }
                }
                bytes += length;
                atlas.put(key, old);
            }
        }
        old.put(0, pixels, pixels.position(), length);
    }
}
