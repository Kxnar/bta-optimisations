package btaoptimisations.texture;

import btaoptimisations.cache.CacheFile;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import net.fabricmc.loader.api.FabricLoader;
import org.lwjgl.opengl.GL41;

/**
 * Makes the smaller versions of a texture (mipmaps) that are used for blocks far away. Each is half as wide and high as the
 * one before. Gives the same pixels as {@code Texture.generateMipmaps}, but faster, because it goes through them in the
 * order in which they are in memory. The result is also kept for the next session.
 */
public final class MipmapGenerator {
    private static final int MAX_LEVELS = 8;

    private MipmapGenerator() {}

    /**
     * Uploads the image and all smaller versions to the texture that is bound.
     *
     * @param buffer scratch space, large enough for the image
     * @param smooth whether to mix four pixels into one. Otherwise the first of them is used
     * @return false if nothing was done, because BTA has to do it
     */
    public static boolean generate(ByteBuffer buffer, BufferedImage image, int levels, boolean smooth) {
        int width = image.getWidth(), height = image.getHeight();
        int[] argb = Picture.pixelsOf(image);
        if (argb == null || levels < 0 || levels > MAX_LEVELS) return false;
        if (width >> levels == 0 || height >> levels == 0 || buffer.capacity() < argb.length * 4) return false;

        String format = "mipmaps-1/" + width + "x" + height + "/" + levels + "/" + smooth;
        var file = new CacheFile(FabricLoader.getInstance().getGameDir(), CacheFile.Kind.MIPMAPS, format, argb);
        byte[] rgba = file.read();
        if (rgba == null) {
            rgba = build(argb, width, height, levels, smooth);
            file.writeAsync(rgba);
        }

        for (int level = 0, offset = 0; level <= levels; level++) {
            int levelWidth = width >> level, levelHeight = height >> level, size = levelWidth * levelHeight * 4;
            buffer.clear().put(rgba, offset, size).flip();
            offset += size;
            GL41.glTexImage2D(
                    GL41.GL_TEXTURE_2D,
                    level,
                    GL41.GL_RGBA,
                    levelWidth,
                    levelHeight,
                    0,
                    GL41.GL_RGBA,
                    GL41.GL_UNSIGNED_BYTE,
                    buffer);
            GL41.glTexParameteri(GL41.GL_TEXTURE_2D, GL41.GL_TEXTURE_MAX_LEVEL, level);
            GL41.glTexParameteri(GL41.GL_TEXTURE_2D, GL41.GL_TEXTURE_MIN_FILTER, GL41.GL_NEAREST_MIPMAP_LINEAR);
        }
        return true;
    }

    /** Returns all versions one after the other, in the format of {@link Picture#writeRgba}. */
    static byte[] build(int[] argb, int width, int height, int levels, boolean smooth) {
        int pixels = 0;
        for (int level = 0; level <= levels; level++) pixels += (width >> level) * (height >> level);
        var rgba = ByteBuffer.allocate(pixels * 4);
        int[] current = argb.clone();
        for (int level = levels; level > 0; level--) colourTransparentPixels(current, width, height, 1 << level);
        for (int level = 0; level <= levels; level++) {
            if (level > 0) current = halve(current, width >> level - 1, width >> level, height >> level, smooth);
            Picture.writeRgba(current, rgba);
            rgba.position(rgba.position() + current.length * 4);
        }
        return rgba.array();
    }

    /**
     * Even a transparent pixel has a colour, often black, and mixing it with its neighbours would give dark edges. So in each
     * square of this size, transparent pixels get the colour of the first visible one.
     */
    private static void colourTransparentPixels(int[] argb, int width, int height, int size) {
        for (int top = 0; top + size <= height; top += size)
            for (int left = 0; left + size <= width; left += size) {
                int visible = firstVisible(argb, width, left, top, size);
                if (visible == 0) continue;
                int colour = visible & 0xFFFFFF;
                for (int y = top; y < top + size; y++)
                    for (int i = y * width + left, end = i + size; i < end; i++)
                        if (argb[i] >>> 24 == 0) argb[i] = colour;
            }
    }

    /** Returns 0 if all pixels of the square are transparent. */
    private static int firstVisible(int[] argb, int width, int left, int top, int size) {
        // Goes column by column like BTA, although lines would be faster. Another order can find another pixel.
        for (int x = left; x < left + size; x++)
            for (int y = top; y < top + size; y++) {
                int pixel = argb[y * width + x];
                if (pixel >>> 24 != 0) return pixel;
            }
        return 0;
    }

    private static int[] halve(int[] from, int fromWidth, int width, int height, boolean smooth) {
        int[] to = new int[width * height];
        for (int y = 0; y < height; y++) {
            int upper = 2 * y * fromWidth, lower = upper + fromWidth;
            for (int x = 0; x < width; x++, upper += 2, lower += 2)
                to[y * width + x] = smooth
                        ? blend(blend(from[upper], from[upper + 1]), blend(from[lower], from[lower + 1]))
                        : from[upper];
        }
        return to;
    }

    /**
     * The same as {@code Texture.blendColor}: the average of two pixels, in which the more transparent one counts less. If
     * one of them is completely transparent, the colour is that of the other.
     */
    static int blend(int first, int second) {
        int alpha1 = first >>> 24, alpha2 = second >>> 24;
        int alpha = (alpha1 + alpha2) / 2;
        if (alpha1 == 0 && alpha2 == 0) alpha1 = alpha2 = 1;
        else {
            if (alpha1 == 0) {
                first = second;
                alpha /= 2;
            }
            if (alpha2 == 0) {
                second = first;
                alpha /= 2;
            }
        }
        int sum = alpha1 + alpha2;
        int red = ((first >> 16 & 0xFF) * alpha1 + (second >> 16 & 0xFF) * alpha2) / sum;
        int green = ((first >> 8 & 0xFF) * alpha1 + (second >> 8 & 0xFF) * alpha2) / sum;
        int blue = ((first & 0xFF) * alpha1 + (second & 0xFF) * alpha2) / sum;
        return alpha << 24 | red << 16 | green << 8 | blue;
    }
}
