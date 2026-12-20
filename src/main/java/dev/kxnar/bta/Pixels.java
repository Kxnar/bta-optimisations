package dev.kxnar.bta;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class Pixels {
    private Pixels() {}

    /** Exact ARGB to RGBA conversion, including hidden RGB in fully transparent texels. */
    public static void write(BufferedImage image, ByteBuffer out) {
        int width = image.getWidth();
        boolean little = out.order() == ByteOrder.LITTLE_ENDIAN;
        int[] row = new int[width];
        for (int y = 0; y < image.getHeight(); y++) {
            image.getRaster().getDataElements(0, y, width, 1, row);
            for (int color : row) {
                int rgba = Integer.rotateLeft(color, 8);
                out.putInt(little ? Integer.reverseBytes(rgba) : rgba);
            }
        }
        out.flip();
    }
}
