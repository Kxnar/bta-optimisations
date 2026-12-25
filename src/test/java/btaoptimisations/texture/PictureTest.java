package btaoptimisations.texture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Copying images into buffers for the graphics card. */
class PictureTest {
    @Test
    void copiesImagesAndPartsOfThem() {
        var random = new Random(123);
        for (int type :
                new int[] {BufferedImage.TYPE_INT_ARGB, BufferedImage.TYPE_3BYTE_BGR, BufferedImage.TYPE_4BYTE_ABGR}) {
            var full = new BufferedImage(64, 32, type);
            for (int y = 0; y < 32; y++) for (int x = 0; x < 64; x++) full.setRGB(x, y, random.nextInt());
            var crop = full.getSubimage(7, 5, 40, 20);
            ByteBuffer cropped = ByteBuffer.allocate(40 * 20 * 4);
            Picture.writeRgba(crop, cropped);
            for (int y = 0; y < 20; y++)
                for (int x = 0; x < 40; x++)
                    assertTrue(cropped.getInt() == Integer.rotateLeft(full.getRGB(7 + x, 5 + y), 8));
            for (var order : List.of(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
                ByteBuffer out = ByteBuffer.allocateDirect(64 * 32 * 4).order(order);
                Picture.writeRgba(full, out);
                assertTrue(out.order() == order && out.position() == 0 && out.limit() == 64 * 32 * 4);
                for (int y = 0; y < 32; y++)
                    for (int x = 0; x < 64; x++) {
                        int c = full.getRGB(x, y);
                        assertTrue(out.get() == (byte) ((c >> 16) & 0xFF));
                        assertTrue(out.get() == (byte) ((c >> 8) & 0xFF));
                        assertTrue(out.get() == (byte) (c & 0xFF));
                        assertTrue(out.get() == (byte) ((c >> 24) & 0xFF));
                    }
            }
        }
    }

    @Test
    void leavesTheBufferReadyToRead() {
        Random random = new Random(12345);
        for (var order : List.of(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            BufferedImage image = new BufferedImage(157, 109, BufferedImage.TYPE_INT_ARGB);
            for (int i = 0; i < 157; i++) for (int j = 0; j < 109; j++) image.setRGB(i, j, random.nextInt());
            var crop = image.getSubimage(7, 4, 113, 82);
            ByteBuffer output = ByteBuffer.allocateDirect(4 * 157 * 109).order(order);
            Picture.writeRgba(crop, output);
            output.order(ByteOrder.BIG_ENDIAN);
            for (int j = 0; j < 82; j++)
                for (int i = 0; i < 113; i++) assertTrue(output.getInt() == Integer.rotateLeft(crop.getRGB(i, j), 8));
            assertFalse(output.hasRemaining());
        }
    }
}
