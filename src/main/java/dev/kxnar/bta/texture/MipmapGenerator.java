package dev.kxnar.bta.texture;

import dev.kxnar.bta.cache.CacheFile;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.awt.image.SinglePixelPackedSampleModel;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;
import org.lwjgl.opengl.GL41;

/**
 * Bit-exact linear mipmap generator with persistent content-addressed RGBA pyramid cache.
 * Preserves stock artifact repair order, exact blendColor integer math, and GL uploads.
 */
public final class MipmapGenerator {
    private static final int MAX_PYRAMID = 12 << 20;

    private MipmapGenerator() {}

    public static boolean generate(
            int textureType, ByteBuffer buffer, BufferedImage image, int levels, boolean smooth) {
        if (image == null
                || image.getClass() != BufferedImage.class
                || image.getType() != BufferedImage.TYPE_INT_ARGB
                || levels < 0
                || levels > 8) return false;
        int width = image.getWidth(), height = image.getHeight();
        if (width <= 0 || height <= 0 || (width >> levels) <= 0 || (height >> levels) <= 0) return false;
        int count = width * height;
        var raster = image.getRaster();
        if (!(raster.getDataBuffer() instanceof DataBufferInt db)
                || db.getNumBanks() != 1
                || db.getOffset() != 0
                || db.getData().length < count
                || !(raster.getSampleModel() instanceof SinglePixelPackedSampleModel sp)
                || sp.getScanlineStride() != width
                || raster.getSampleModelTranslateX() != 0
                || raster.getSampleModelTranslateY() != 0) return false;
        if (buffer.capacity() < count * 4) return false;
        int totalBytes = pyramidBytes(width, height, levels);
        if (totalBytes <= 0 || totalBytes > MAX_PYRAMID) return false;

        int[] src = db.getData();
        Path gameDir = gameDirOrNull();
        CacheFile cache = gameDir != null
                ? CacheFile.forInts(
                        gameDir,
                        "menu-",
                        24,
                        6,
                        MAX_PYRAMID,
                        "mip1/" + width + "x" + height + "/" + levels + "/" + smooth,
                        src,
                        count)
                : null;
        byte[] pyramid = cache != null ? cache.read() : null;
        if (pyramid == null || pyramid.length != totalBytes) {
            pyramid = buildPyramid(src, width, height, levels, smooth);
            if (cache != null) cache.writeAsync(pyramid);
        }
        uploadPyramid(textureType, buffer, pyramid, width, height, levels);
        return true;
    }

    static int pyramidBytes(int width, int height, int levels) {
        long total = 0;
        int w = width, h = height;
        for (int level = 0; level <= levels; level++) {
            total += (long) w * h * 4L;
            w >>>= 1;
            h >>>= 1;
        }
        return total > Integer.MAX_VALUE ? -1 : (int) total;
    }

    public static byte[] buildPyramid(int[] src, int width, int height, int levels, boolean smooth) {
        int count = width * height;
        int[] data = new int[count];
        System.arraycopy(src, 0, data, 0, count);

        // Exact stock artifact repair: outer level = levels..1, tile (x,y), inner scan i then j.
        for (int level = levels; level > 0; --level) {
            int lod = 1 << level;
            int tilesX = width / lod;
            int tilesY = height / lod;
            for (int x = 0; x < tilesX; ++x) {
                int bx = x * lod;
                for (int y = 0; y < tilesY; ++y) {
                    int by = y * lod;
                    boolean found = false;
                    int rgb = 0;
                    search:
                    for (int i = 0; i < lod; ++i) {
                        int col = bx + i;
                        for (int j = 0; j < lod; ++j) {
                            int color = data[(by + j) * width + col];
                            if ((color >>> 24) > 0) {
                                rgb = color & 0xFFFFFF;
                                found = true;
                                break search;
                            }
                        }
                    }
                    if (!found) continue;
                    for (int j = 0; j < lod; ++j) {
                        int row = (by + j) * width + bx;
                        for (int i = 0; i < lod; ++i) {
                            int idx = row + i;
                            if ((data[idx] >>> 24) == 0) data[idx] = rgb;
                        }
                    }
                }
            }
        }

        byte[] pyramid = new byte[pyramidBytes(width, height, levels)];
        IntBuffer dst = ByteBuffer.wrap(pyramid).order(ByteOrder.BIG_ENDIAN).asIntBuffer();
        int dstPos = 0;

        int prevWidth = width;
        int curWidth = width;
        int curHeight = height;
        int[] cur = data;
        for (int level = 0; level <= levels; ++level) {
            if (level > 0) {
                int[] next = new int[curWidth * curHeight];
                if (smooth) {
                    for (int y = 0; y < curHeight; ++y) {
                        int row0 = (y << 1) * prevWidth;
                        int row1 = row0 + prevWidth;
                        int outRow = y * curWidth;
                        for (int x = 0; x < curWidth; ++x) {
                            int x1 = x << 1;
                            int c0 = cur[row0 + x1];
                            int c1 = cur[row0 + x1 + 1];
                            int c2 = cur[row1 + x1];
                            int c3 = cur[row1 + x1 + 1];
                            next[outRow + x] = blendColor(blendColor(c0, c1), blendColor(c2, c3));
                        }
                    }
                } else {
                    for (int y = 0; y < curHeight; ++y) {
                        int row0 = (y << 1) * prevWidth;
                        int outRow = y * curWidth;
                        for (int x = 0; x < curWidth; ++x) {
                            next[outRow + x] = cur[row0 + (x << 1)];
                        }
                    }
                }
                cur = next;
            }
            int len = cur.length;
            for (int i = 0; i < len; ++i) {
                dst.put(dstPos++, Integer.rotateLeft(cur[i], 8));
            }
            prevWidth = curWidth;
            curWidth >>>= 1;
            curHeight >>>= 1;
        }
        return pyramid;
    }

    private static void uploadPyramid(
            int textureType, ByteBuffer buffer, byte[] pyramid, int width, int height, int levels) {
        int off = 0;
        int w = width, h = height;
        for (int level = 0; level <= levels; ++level) {
            int len = w * h * 4;
            buffer.position(0).limit(buffer.capacity());
            buffer.put(pyramid, off, len);
            buffer.flip();
            GL41.glTexImage2D(textureType, level, 6408, w, h, 0, 6408, 5121, buffer);
            GL41.glTexParameteri(textureType, 33085, level);
            GL41.glTexParameteri(textureType, 10241, 9986);
            off += len;
            w >>>= 1;
            h >>>= 1;
        }
    }

    public static int blendColor(int color0, int color1) {
        int alpha0 = color0 >>> 24;
        int alpha1 = color1 >>> 24;
        int alphaAvg = (alpha0 + alpha1) / 2;
        if (alpha0 == 0 && alpha1 == 0) {
            alpha0 = 1;
            alpha1 = 1;
        } else {
            if (alpha0 == 0) {
                color0 = color1;
                alphaAvg /= 2;
            }
            if (alpha1 == 0) {
                color1 = color0;
                alphaAvg /= 2;
            }
        }
        int r0 = (color0 >> 16 & 0xFF) * alpha0;
        int g0 = (color0 >> 8 & 0xFF) * alpha0;
        int b0 = (color0 & 0xFF) * alpha0;
        int r1 = (color1 >> 16 & 0xFF) * alpha1;
        int g1 = (color1 >> 8 & 0xFF) * alpha1;
        int b1 = (color1 & 0xFF) * alpha1;
        int sum = alpha0 + alpha1;
        return alphaAvg << 24 | ((r0 + r1) / sum) << 16 | ((g0 + g1) / sum) << 8 | ((b0 + b1) / sum);
    }

    private static Path gameDirOrNull() {
        try {
            return FabricLoader.getInstance().getGameDir();
        } catch (Throwable ignored) {
            return null;
        }
    }
}
