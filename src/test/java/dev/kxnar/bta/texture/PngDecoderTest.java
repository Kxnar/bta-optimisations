package dev.kxnar.bta.texture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import net.minecraft.core.world.noise.ImprovedPerlinNoise;
import org.junit.jupiter.api.Test;

/** Our PNG decoder against Java's. It returns null for anything that it does not decode exactly. */
class PngDecoderTest {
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
    void decodesTrueColourLikeJava() throws IOException {
        var random = new Random(42);
        for (int type : new int[] {BufferedImage.TYPE_INT_ARGB, BufferedImage.TYPE_3BYTE_BGR}) {
            byte[] png = encode(randomImage(32, 24, type, random));
            var expected = ImageIO.read(new ByteArrayInputStream(png));
            var decoded = PngDecoder.decode(png);
            assertEquals(32, decoded.width());
            assertEquals(24, decoded.height());
            assertArrayEquals(expected.getRGB(0, 0, 32, 24, null, 0, 32), decoded.argb());
        }
    }

    @Test
    void leavesOtherFormatsToJava() throws IOException {
        var random = new Random(42);
        assertNull(PngDecoder.decode(encode(randomImage(32, 24, BufferedImage.TYPE_BYTE_INDEXED, random))));
        assertNull(PngDecoder.decode(encode(randomImage(16, 16, BufferedImage.TYPE_BYTE_GRAY, random))));
    }

    @Test
    void refusesDamagedFiles() throws IOException {
        byte[] png = encode(randomImage(32, 24, BufferedImage.TYPE_INT_ARGB, new Random(42)));
        png[png.length - 1] ^= 1;
        assertNull(PngDecoder.decode(png));
        assertNull(PngDecoder.decode(new byte[] {1, 2, 3, 4}));
    }

    @Test
    void decodesDirectlyIntoABuffer() throws IOException {
        var image = randomImage(32, 16, BufferedImage.TYPE_INT_ARGB, new Random(2026));
        int[] size = new int[2];
        ByteBuffer buffer = PngDecoder.decodeDirectRgba(encode(image), size);
        assertArrayEquals(new int[] {32, 16}, size);
        byte[] pixels = new byte[32 * 16 * 4];
        buffer.get(pixels);
        PngDecoder.freeRgba(buffer);
        ByteBuffer expected = ByteBuffer.allocate(32 * 16 * 4);
        PixelCopy.write(image, expected);
        assertArrayEquals(expected.array(), pixels);
    }

    @Test
    void decodesEveryImageOfTheGameLikeJava() throws Exception {
        var path = Paths.get(ImprovedPerlinNoise.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        int count = 0, menu = 0;
        try (var jar = new ZipFile(path.toFile())) {
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (!entry.getName().endsWith(".png") || entry.getSize() > 1048576) continue;
                byte[] raw;
                try (var file = jar.getInputStream(entry)) {
                    raw = file.readAllBytes();
                }
                var fast = PngDecoder.decode(raw);
                if (fast == null) continue;
                var expected = ImageIO.read(new ByteArrayInputStream(raw));
                int w = fast.width(), h = fast.height();
                if (expected == null
                        || w != expected.getWidth()
                        || h != expected.getHeight()
                        || !Arrays.equals(fast.argb(), expected.getRGB(0, 0, w, h, null, 0, w)))
                    fail("PNG mismatch " + entry.getName());
                count++;
                if (entry.getName().startsWith("bg/")) menu++;
            }
        }
        assertTrue(menu == 33 && count > menu);
    }
}
