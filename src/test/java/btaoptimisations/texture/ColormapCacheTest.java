package btaoptimisations.texture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Random;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/** The tables of colours by climate, against BTA's way to load them. */
class ColormapCacheTest {
    private static byte[] randomImage(int width, int height, int type) throws IOException {
        var random = new Random(42);
        var image = new BufferedImage(width, height, type);
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) image.setRGB(x, y, random.nextInt());
        var out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", out));
        return out.toByteArray();
    }

    @Test
    void stretchesImagesLikeJava() throws IOException {
        int[][] sizes = {{1, 1}, {16, 16}, {256, 1}, {1, 256}, {64, 128}, {256, 256}};
        for (int[] size : sizes) {
            byte[] png = randomImage(size[0], size[1], BufferedImage.TYPE_3BYTE_BGR);
            assertArrayEquals(
                    ColormapCache.decodeLikeBta(png), ColormapCache.decodeQuickly(png), size[0] + "x" + size[1]);
        }
    }

    @Test
    void transparentPixelsAreOnlyKeptWithoutStretching() throws IOException {
        byte[] whole = randomImage(256, 256, BufferedImage.TYPE_INT_ARGB);
        assertArrayEquals(ColormapCache.decodeLikeBta(whole), ColormapCache.decodeQuickly(whole));
        assertNull(ColormapCache.decodeQuickly(randomImage(16, 16, BufferedImage.TYPE_INT_ARGB)));
    }

    @Test
    void leavesUnusualSizesToJava() throws IOException {
        assertNull(ColormapCache.decodeQuickly(randomImage(100, 100, BufferedImage.TYPE_3BYTE_BGR)));
        assertNull(ColormapCache.decodeQuickly(randomImage(512, 16, BufferedImage.TYPE_3BYTE_BGR)));
    }
}
