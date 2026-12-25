package btaoptimisations.texture;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.awt.image.SinglePixelPackedSampleModel;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * The pixels of an image, line by line from the top left. Reading them from an array is many times faster than calling
 * {@code BufferedImage.getRGB} for each.
 *
 * <p>A pixel is one int with four bytes: {@code 0xAARRGGBB} for alpha, red, green and blue. So {@code pixel >>> 24} is alpha,
 * and {@code pixel >> 16 & 0xFF} is red.
 */
public record Picture(int width, int height, int[] argb) {
    public static Picture copyOf(BufferedImage image) {
        int width = image.getWidth(), height = image.getHeight();
        return new Picture(width, height, image.getRGB(0, 0, width, height, null, 0, width));
    }

    public BufferedImage toImage() {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        System.arraycopy(argb, 0, pixelsOf(image), 0, argb.length);
        return image;
    }

    /** The array in which the image itself has its pixels, or null if it does not store them like this. */
    public static int[] pixelsOf(BufferedImage image) {
        if (image.getClass() != BufferedImage.class || image.getType() != BufferedImage.TYPE_INT_ARGB) return null;
        var raster = image.getRaster();
        // Not if it is a part of a larger image.
        boolean isWhole = raster.getSampleModelTranslateX() == 0
                && raster.getSampleModelTranslateY() == 0
                && raster.getSampleModel() instanceof SinglePixelPackedSampleModel layout
                && layout.getScanlineStride() == image.getWidth()
                && raster.getDataBuffer().getSize() == image.getWidth() * image.getHeight();
        return isWhole && raster.getDataBuffer() instanceof DataBufferInt data ? data.getData() : null;
    }

    /** Fills a buffer with an image in the format that OpenGL wants: red, green, blue and alpha, with one byte each. */
    public static void writeRgba(BufferedImage image, ByteBuffer out) {
        int[] argb = pixelsOf(image);
        if (argb == null) argb = copyOf(image).argb;
        out.clear();
        writeRgba(argb, out);
        out.position(0).limit(argb.length * 4);
    }

    /**
     * Writes from the position of the buffer on, but does not move it.
     *
     * <p>Rotating by 8 bits moves everything up by one byte, and what falls out at the top comes back in at the bottom:
     * 0xAARRGGBB becomes 0xRRGGBBAA. Big endian means that the upper byte, which is now red, comes first in memory.
     */
    static void writeRgba(int[] argb, ByteBuffer out) {
        var rgba = out.duplicate().order(ByteOrder.BIG_ENDIAN).asIntBuffer();
        for (int i = 0; i < argb.length; i++) rgba.put(i, Integer.rotateLeft(argb[i], 8));
    }
}
