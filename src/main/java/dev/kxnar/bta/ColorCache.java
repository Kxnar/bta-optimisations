package dev.kxnar.bta;

import java.awt.Graphics;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.*;
import javax.imageio.ImageIO;
import net.minecraft.client.render.colorizer.*;
import net.minecraft.client.render.texturepack.*;

/**
 * Content-addressed colormap pixel cache with fast exact PNG decoding.
 * Always returns an independent ColorMap copy and never caches missing paths.
 */
public final class ColorCache {
    private static final int MAX_ENTRIES = 64;
    private static final int MAX_SOURCE = 512 << 10;
    private record Key(byte[] bytes) {
        @Override public int hashCode() { return Arrays.hashCode(bytes); }
        @Override public boolean equals(Object o) { return o instanceof Key k && Arrays.equals(bytes, k.bytes); }
    }

    private static final Map<Key, int[]> CACHE = Collections.synchronizedMap(
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<Key, int[]> eldest) {
                    return size() > MAX_ENTRIES;
                }
            });

    private ColorCache() {}

    public static ColorMap load(TexturePack pack, String path) {
        try (InputStream in=pack.getResourceAsStream(path)) {
            if (in==null) return null;
            byte[] raw=in.readNBytes(MAX_SOURCE+1);
            int[] pixels;
            if (raw.length<=MAX_SOURCE) pixels=decodeOrCached(raw,path);
            else pixels=fromImage(ImageIO.read(new SequenceInputStream(new ByteArrayInputStream(raw),in)));
            ColorMap map=new ColorMap();
            System.arraycopy(pixels,0,map.buffer,0,map.buffer.length);
            return map;
        } catch (IOException failure) {
            throw new RuntimeException("Loading colormap '"+path+"'",failure);
        }
    }

    private static int[] decodeOrCached(byte[] raw, String path) {
        Key key = new Key(raw);
        int[] cached = CACHE.get(key);
        if (cached != null) return cached;
        int[] pixels = decodePixels(raw, path);
        if (pixels != null) CACHE.putIfAbsent(key, pixels);
        return pixels;
    }

    static int[] decodePixels(byte[] raw, String path) {
        PngFast.Image fast = PngFast.decode(raw);
        if (fast != null) {
            if (fast.width() == 1 && fast.height() == 1) {
                int[] buf = new int[65536];
                Arrays.fill(buf, fast.argb()[0]);
                return buf;
            }
            if (fast.width() == 256 && fast.height() == 256) {
                return fast.argb();
            }
        }
        BufferedImage image;
        try {
            image = ImageIO.read(new ByteArrayInputStream(raw));
        } catch (Exception e) {
            throw new RuntimeException("Loading colormap: '" + path + "'", e);
        }
        if (image == null) throw new RuntimeException("Loading colormap: '" + path + "'");
        return fromImage(image);
    }

    private static int[] fromImage(BufferedImage image) {
        int[] buf = new int[65536];
        if (image.getWidth() == 1 && image.getHeight() == 1) {
            Arrays.fill(buf, image.getRGB(0, 0));
            return buf;
        }
        if (image.getWidth() != 256 || image.getHeight() != 256) {
            BufferedImage fixed = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
            Graphics g = fixed.getGraphics();
            g.drawImage(image, 0, 0, 256, 256, null);
            g.dispose();
            image = fixed;
        }
        image.getRGB(0, 0, 256, 256, buf, 0, 256);
        return buf;
    }
}
