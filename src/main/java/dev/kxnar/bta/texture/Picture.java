package dev.kxnar.bta.texture;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.awt.image.SinglePixelPackedSampleModel;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * The pixels of an image, line by line from the top left, as {@code 0xAARRGGBB}. Going through them in an array
 * is many times faster than {@code BufferedImage.getRGB} for each of them.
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

    /** The array in which an image itself has its pixels, or null if it stores them in some other way. */
    public static int[] pixelsOf(BufferedImage image) {
        if (image.getClass() != BufferedImage.class || image.getType() != BufferedImage.TYPE_INT_ARGB) return null;
        var raster = image.getRaster();
        // An image can also be a part of a larger one.
        boolean whole = raster.getSampleModelTranslateX() == 0
                && raster.getSampleModelTranslateY() == 0
                && raster.getSampleModel() instanceof SinglePixelPackedSampleModel layout
                && layout.getScanlineStride() == image.getWidth()
                && raster.getDataBuffer().getSize() == image.getWidth() * image.getHeight();
        return whole && raster.getDataBuffer() instanceof DataBufferInt data ? data.getData() : null;
    }

    /** Puts an image into a buffer the way OpenGL wants it: four bytes for red, green, blue and alpha. */
    public static void writeRgba(BufferedImage image, ByteBuffer out) {
        int[] argb = pixelsOf(image);
        if (argb == null) argb = copyOf(image).argb;
        out.clear();
        writeRgba(argb, out);
        out.position(0).limit(argb.length * 4);
    }

    /** The same from the position of the buffer on, which does not change. */
    static void writeRgba(int[] argb, ByteBuffer out) {
        var rgba = out.duplicate().order(ByteOrder.BIG_ENDIAN).asIntBuffer();
        for (int i = 0; i < argb.length; i++) rgba.put(i, Integer.rotateLeft(argb[i], 8));
    }
}
