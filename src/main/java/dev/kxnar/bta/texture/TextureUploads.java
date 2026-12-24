package dev.kxnar.bta.texture;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import java.nio.ByteBuffer;
import java.util.HashMap;
import org.lwjgl.opengl.GL41;

/** Render-thread cache scoped to one atlas layout. The lightmap is a separate texture. */
public final class TextureUploads {
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_RECORDS = 4096;
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private static final HashMap<Key, Entry> atlas = new HashMap<>();
    private static final Int2IntOpenHashMap maxLevels = new Int2IntOpenHashMap();
    private static final Key probe = new Key();
    private static ByteBuffer light;
    private static int lightId, bytes;
    private static long avoided;
    private static long atlasVersion, lightVersion;

    public static long atlasVersion() {
        return atlasVersion;
    }

    public static long lightVersion() {
        return lightVersion;
    }

    private static boolean lastUploaded;

    static {
        maxLevels.defaultReturnValue(-1);
    }

    private static final class Key {
        int id, level, x, y, width, height;

        Key() {}

        Key(int id, int level, int x, int y, int width, int height) {
            this.id = id;
            this.level = level;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }

        Key set(int id, int level, int x, int y, int width, int height) {
            this.id = id;
            this.level = level;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            return this;
        }

        boolean overlaps(Key other) {
            return id == other.id
                    && level == other.level
                    && x < other.x + other.width
                    && other.x < x + width
                    && y < other.y + other.height
                    && other.y < y + height;
        }

        boolean overlapsBase(int oid, int ox, int oy, int ow, int oh) {
            return id == oid && level == 0 && x < ox + ow && ox < x + width && y < oy + oh && oy < y + height;
        }

        @Override
        public int hashCode() {
            int h = id;
            h = 31 * h + level;
            h = 31 * h + x;
            h = 31 * h + y;
            h = 31 * h + width;
            return 31 * h + height;
        }

        @Override
        public boolean equals(Object object) {
            if (this == object) return true;
            if (!(object instanceof Key key)) return false;
            return id == key.id
                    && level == key.level
                    && x == key.x
                    && y == key.y
                    && width == key.width
                    && height == key.height;
        }
    }

    private static final class Entry {
        ByteBuffer data;
        int cleanMipLevel;

        Entry(ByteBuffer data) {
            this.data = data;
        }
    }

    private TextureUploads() {}

    public static void reset() {
        atlasVersion++;
        lightVersion++;
        atlas.clear();
        maxLevels.clear();
        bytes = lightId = 0;
        light = null;
    }

    public static int maxLevel(int id, int target, int pname) {
        if (id <= 0 || target != GL41.GL_TEXTURE_2D || pname != GL41.GL_TEXTURE_MAX_LEVEL)
            return GL41.glGetTexParameteri(target, pname);
        int cached = maxLevels.get(id);
        if (cached >= 0) {
            if (AUDIT && cached != GL41.glGetTexParameteri(target, pname)) throw new AssertionError("cached maxLevel");
            return cached;
        }
        int val = GL41.glGetTexParameteri(target, pname);
        if (val >= 0) maxLevels.put(id, val);
        return val;
    }

    public static boolean lastUploaded() {
        return lastUploaded;
    }

    /** Upload pixels the caller already verified changed, avoiding duplicate CPU copies and mismatch scans. */
    public static void submitDirect(
            int id,
            int target,
            int level,
            int x,
            int y,
            int width,
            int height,
            int format,
            int type,
            ByteBuffer pixels) {
        if (id <= 0 || target != GL41.GL_TEXTURE_2D) {
            reset();
            GL41.glTexSubImage2D(target, level, x, y, width, height, format, type, pixels);
            lastUploaded = true;
            return;
        }
        if (!atlas.isEmpty()) {
            Key key = probe.set(id, level, x, y, width, height);
            var entries = atlas.entrySet().iterator();
            while (entries.hasNext()) {
                var entry = entries.next();
                if (key.overlaps(entry.getKey())) {
                    bytes -= entry.getValue().data.capacity();
                    entries.remove();
                }
            }
        }
        atlasVersion++;
        GL41.glTexSubImage2D(target, level, x, y, width, height, format, type, pixels);
        lastUploaded = true;
    }

    public static void submit(
            int id,
            boolean lightmap,
            int target,
            int level,
            int x,
            int y,
            int width,
            int height,
            int format,
            int type,
            ByteBuffer pixels) {
        int length = pixels.remaining();
        if (id <= 0
                || target != GL41.GL_TEXTURE_2D
                || type != GL41.GL_UNSIGNED_BYTE
                || format != GL41.GL_RGBA
                || length == 0
                || length != (long) width * height * 4
                || length > MAX_BYTES) {
            reset();
            GL41.glTexSubImage2D(target, level, x, y, width, height, format, type, pixels);
            lastUploaded = true;
            return;
        }
        if (lightmap) {
            ByteBuffer old = id == lightId ? light : null;
            if (old != null && old.mismatch(pixels) < 0) {
                if (AUDIT && ++avoided % 4096 == 0) System.out.println("AUDIT identical uploads=" + avoided);
                lastUploaded = false;
                return;
            }
            lightVersion++;
            GL41.glTexSubImage2D(target, level, x, y, width, height, format, type, pixels);
            if (old == null || old.capacity() != length) {
                old = ByteBuffer.allocate(length);
                lightId = id;
                light = old;
            }
            old.put(0, pixels, pixels.position(), length);
            lastUploaded = true;
            return;
        }
        Key key = probe.set(id, level, x, y, width, height);
        Entry entry = atlas.get(key);
        if (entry != null && entry.data.mismatch(pixels) < 0) {
            if (AUDIT && ++avoided % 4096 == 0) System.out.println("AUDIT identical uploads=" + avoided);
            lastUploaded = false;
            return;
        }
        atlasVersion++;
        GL41.glTexSubImage2D(target, level, x, y, width, height, format, type, pixels);
        if (entry == null || entry.data.capacity() != length) {
            ByteBuffer buf = ByteBuffer.allocate(length);
            entry = new Entry(buf);
            if (bytes + length > MAX_BYTES || atlas.size() >= MAX_RECORDS) {
                atlas.clear();
                bytes = 0;
            }
            // Newly encountered rectangles can overwrite older data at the same mip.
            // Maintain disjoint cached areas so steady-state hits need just one lookup.
            int bx = x << level, by = y << level, bw = width << level, bh = height << level;
            var entries = atlas.entrySet().iterator();
            while (entries.hasNext()) {
                var e = entries.next();
                Key k = e.getKey();
                if (key.overlaps(k)) {
                    bytes -= e.getValue().data.capacity();
                    entries.remove();
                } else if (level > 0 && k.overlapsBase(id, bx, by, bw, bh)) {
                    e.getValue().cleanMipLevel = 0;
                }
            }
            bytes += length;
            atlas.put(new Key(id, level, x, y, width, height), entry);
        } else {
            entry.cleanMipLevel = 0;
            if (level > 0) {
                int bx = x << level, by = y << level, bw = width << level, bh = height << level;
                for (var e : atlas.entrySet()) {
                    if (e.getKey().overlapsBase(id, bx, by, bw, bh)) e.getValue().cleanMipLevel = 0;
                }
            }
        }
        entry.data.put(0, pixels, pixels.position(), length);
        lastUploaded = true;
    }

    public static boolean mipsClean(int id, int x, int y, int width, int height, int maxLevel) {
        if (id <= 0 || maxLevel <= 0) return false;
        Entry entry = atlas.get(probe.set(id, 0, x, y, width, height));
        return entry != null && entry.cleanMipLevel >= maxLevel;
    }

    public static void markMipsClean(int id, int x, int y, int width, int height, int maxLevel) {
        if (id <= 0 || maxLevel <= 0) return;
        Entry entry = atlas.get(probe.set(id, 0, x, y, width, height));
        if (entry != null) entry.cleanMipLevel = maxLevel;
    }
}
