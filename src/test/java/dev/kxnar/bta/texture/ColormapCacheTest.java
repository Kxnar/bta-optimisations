package dev.kxnar.bta.texture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tables of biome colours, as images and in the file that keeps them between sessions. */
class ColormapCacheTest {
    @BeforeEach
    @AfterEach
    void forget() {
        ColormapCache.resetForTest();
    }

    private static byte[] encode(BufferedImage image) throws IOException {
        var out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", out));
        return out.toByteArray();
    }

    private static BufferedImage randomImage(int width, int height, int type, Random random) {
        var image = new BufferedImage(width, height, type);
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) image.setRGB(x, y, random.nextInt());
        return image;
    }

    @Test
    void oneColourFillsTheWholeTable() throws Exception {
        var image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xFF336699);
        int[] table = ColormapCache.decodePixels(encode(image), "1x1.png");
        assertEquals(65536, table.length);
        assertTrue(Arrays.stream(table).allMatch(colour -> colour == 0xFF336699));
    }

    @Test
    void tableHasThePixelsOfTheImage() throws Exception {
        var image = randomImage(256, 256, BufferedImage.TYPE_INT_ARGB, new Random(42));
        int[] table = ColormapCache.decodePixels(encode(image), "256.png");
        for (int x = 0; x < 256; x++) for (int y = 0; y < 256; y++) assertEquals(image.getRGB(x, y), table[y << 8 | x]);
    }

    @Test
    void comesBackFromTheFile(@TempDir Path game) throws Exception {
        var random = new Random(31415);
        byte[] indexed = encode(randomImage(256, 256, BufferedImage.TYPE_BYTE_INDEXED, random));
        byte[] gray = encode(randomImage(256, 256, BufferedImage.TYPE_BYTE_GRAY, random));
        // Only formats that our own decoder leaves to Java are worth keeping.
        assertNull(PngDecoder.decode(indexed));
        assertNull(PngDecoder.decode(gray));
        int[] first = ColormapCache.decodeWithDirForTest(game, indexed, "indexed.png");
        int[] second = ColormapCache.decodeWithDirForTest(game, gray, "gray.png");
        Path file = game.resolve(".bta-optimisations/menu-30.bin");
        assertTrue(Files.isRegularFile(file));

        ColormapCache.resetForTest();
        ColormapCache.preloadBundle(game);
        assertArrayEquals(first, ColormapCache.decodeWithDirForTest(game, indexed, "indexed.png"));
        assertArrayEquals(second, ColormapCache.decodeWithDirForTest(game, gray, "gray.png"));

        byte[] damaged = Files.readAllBytes(file);
        damaged[damaged.length / 2] ^= 0x55;
        Files.write(file, damaged);
        ColormapCache.resetForTest();
        ColormapCache.preloadBundle(game);
        assertArrayEquals(first, ColormapCache.decodeWithDirForTest(game, indexed, "indexed.png"));
    }
}
