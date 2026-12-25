package dev.kxnar.bta.texture;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.awt.image.SinglePixelPackedSampleModel;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

public final class PixelCopy {
    private PixelCopy() {}

    /** Exact ARGB to RGBA conversion, including hidden RGB in fully transparent texels. */
    public static void write(BufferedImage image, ByteBuffer out) {
        int width = image.getWidth(), height = image.getHeight();
        int count = width * height;
        var raster = image.getRaster();
        if (image.getType() == BufferedImage.TYPE_INT_ARGB
                && raster.getDataBuffer() instanceof DataBufferInt db
                && db.getNumBanks() == 1
                && db.getOffset() == 0
                && db.getData().length >= count
                && raster.getSampleModel() instanceof SinglePixelPackedSampleModel sp
                && sp.getScanlineStride() == width
                && raster.getSampleModelTranslateX() == 0
                && raster.getSampleModelTranslateY() == 0) {
            int[] src = db.getData();
            ByteOrder saved = out.order();
            IntBuffer dst = out.order(ByteOrder.BIG_ENDIAN).asIntBuffer();
            for (int i = 0; i < count; i++) dst.put(i, Integer.rotateLeft(src[i], 8));
            out.order(saved);
            out.position(0);
            out.limit(count * 4);
            return;
        }
        ByteOrder saved = out.order();
        IntBuffer dst = out.order(ByteOrder.BIG_ENDIAN).asIntBuffer();
        int[] row = new int[width];
        int base = 0;
        if (image.getType() == BufferedImage.TYPE_INT_ARGB) {
            for (int y = 0; y < height; y++) {
                raster.getDataElements(0, y, width, 1, row);
                for (int x = 0; x < width; x++) dst.put(base + x, Integer.rotateLeft(row[x], 8));
                base += width;
            }
        } else {
            for (int y = 0; y < height; y++) {
                image.getRGB(0, y, width, 1, row, 0, width);
                for (int x = 0; x < width; x++) dst.put(base + x, Integer.rotateLeft(row[x], 8));
                base += width;
            }
        }
        out.order(saved);
        out.position(0);
        out.limit(count * 4);
    }
}
