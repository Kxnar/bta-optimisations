package dev.kxnar.bta.texture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.kxnar.bta.LinkTestDirectory;
import dev.kxnar.bta.cache.CacheFile;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Decoded textures that are kept between sessions. Whatever is wrong with the file, the pixels must be right. */
class AtlasPixelCacheTest {
    @TempDir
    Path game;

    private Path file;
    /** How often the ordinary decoder was needed. */
    private int decodes;

    @BeforeEach
    void place() {
        file = game.resolve(".bta-optimisations/atlas-0.bin");
        assertTrue(PngDecoder.onlyJavaDecodes());
    }

    private BufferedImage original(InputStream stream) throws IOException {
        decodes++;
        try (stream) {
            return ImageIO.read(stream);
        }
    }

    private BufferedImage read(AtlasPixelCache cache, byte[] encoded) throws IOException {
        var stream = new ByteArrayInputStream(encoded) {
            int closes;

            @Override
            public void close() {
                ++closes;
            }
        };
        try {
            return cache.read(stream, null, false, this::original);
        } finally {
            assertEquals(1, stream.closes, "the stream has to be closed once");
        }
    }

    private static void finish(AtlasPixelCache cache, boolean success) {
        cache.finish(success);
        CacheFile.awaitWrites();
    }

    private static byte[] png(int type, long seed) throws IOException {
        BufferedImage image = new BufferedImage(21, 37, type);
        var random = new Random(seed);
        for (int y = 0; y < 37; y++)
            for (int x = 0; x < 21; x++) image.setRGB(x, y, x == 0 ? random.nextInt() & 0xffffff : random.nextInt());
        var body = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", body));
        return body.toByteArray();
    }

    private static void check(BufferedImage image, byte[] encoded) throws IOException {
        var expected = ImageIO.read(new ByteArrayInputStream(encoded));
        assertArrayEquals(expected.getRGB(0, 0, 21, 37, null, 0, 21), image.getRGB(0, 0, 21, 37, null, 0, 21));
    }

    /** One image of each format that Java decodes in its own way. */
    private static List<byte[]> samples() throws IOException {
        List<byte[]> samples = new ArrayList<>();
        for (int type : new int[] {
            BufferedImage.TYPE_INT_ARGB,
            BufferedImage.TYPE_3BYTE_BGR,
            BufferedImage.TYPE_BYTE_INDEXED,
            BufferedImage.TYPE_BYTE_BINARY,
            BufferedImage.TYPE_USHORT_GRAY
        }) samples.add(png(type, 845));
        return samples;
    }

    /** Decodes these once and keeps the result, as the first session does. */
    private byte[] fill(List<byte[]> samples) throws IOException {
        var first = new AtlasPixelCache(game);
        for (var sample : samples) read(first, sample);
        finish(first, true);
        decodes = 0;
        return Files.readAllBytes(file);
    }

    @Test
    void decodesEachImageOnceAndHandsOutCopies() throws IOException {
        var cache = new AtlasPixelCache(game);
        List<byte[]> samples = samples();
        for (var sample : samples) {
            read(cache, sample).setRGB(0, 0, -1);
            check(read(cache, sample), sample);
        }
        assertEquals(samples.size(), decodes);
    }

    @Test
    void writesNothingAfterAFailedReload() throws IOException {
        var cache = new AtlasPixelCache(game);
        read(cache, samples().get(0));
        finish(cache, false);
        assertFalse(Files.exists(file));
        finish(cache, true);
        assertTrue(Files.exists(file));
    }

    @Test
    void theNextSessionDecodesNothing() throws IOException {
        List<byte[]> samples = samples();
        byte[] written = fill(samples);
        var cache = new AtlasPixelCache(game);
        Collections.reverse(samples);
        for (var sample : samples) check(read(cache, sample), sample);
        assertEquals(0, decodes);
        finish(cache, true);
        assertArrayEquals(written, Files.readAllBytes(file));
    }

    @Test
    void aChangedImageIsDecodedAgain() throws IOException {
        byte[] written = fill(samples());
        var cache = new AtlasPixelCache(game);
        byte[] changed = png(BufferedImage.TYPE_INT_ARGB, 846);
        check(read(cache, changed), changed);
        assertEquals(1, decodes);
        finish(cache, false);
        assertArrayEquals(written, Files.readAllBytes(file));
    }

    @Test
    void aDamagedFileIsReplaced() throws IOException {
        byte[] sample = samples().get(0);
        byte[] written = fill(List.of(sample));
        byte[] flipped = written.clone();
        flipped[flipped.length / 2] ^= 7;
        for (var damaged : List.of(flipped, new byte[0], Arrays.copyOf(written, written.length - 1))) {
            Files.write(file, damaged);
            decodes = 0;
            var cache = new AtlasPixelCache(game);
            check(read(cache, sample), sample);
            assertEquals(1, decodes);
            finish(cache, true);
            check(read(new AtlasPixelCache(game), sample), sample);
            assertEquals(1, decodes);
        }
    }

    @Test
    void streamsMayDeliverLessThanAskedFor() throws IOException {
        byte[] sample = samples().get(0);
        fill(List.of(sample));
        var stream = new ByteArrayInputStream(sample) {
            @Override
            public int available() {
                return 1;
            }
        };
        check(new AtlasPixelCache(game).read(stream, null, false, this::original), sample);
        assertEquals(0, decodes);
    }

    @Test
    void largeFilesAndThoseThatAreNoImagesAreNotKept() throws IOException {
        byte[] sample = samples().get(0);
        fill(List.of(sample));
        var cache = new AtlasPixelCache(game);
        check(read(cache, Arrays.copyOf(sample, 140000)), sample);
        assertNull(read(cache, new byte[] {1, 2, 3}));
        assertNull(read(cache, new byte[] {1, 2, 3}));
        assertEquals(3, decodes);
    }

    @Test
    void doesNotFollowALink(@TempDir(factory = LinkTestDirectory.class) Path directory) throws IOException {
        game = directory;
        place();
        byte[] sample = samples().get(0);
        fill(List.of(sample));
        Path elsewhere = Files.writeString(game.resolve("untouched"), "test");
        Files.delete(file);
        Files.createSymbolicLink(file, elsewhere);
        var cache = new AtlasPixelCache(game);
        check(read(cache, sample), sample);
        finish(cache, true);
        assertTrue(Files.isSymbolicLink(file));
        assertEquals("test", Files.readString(elsewhere));
    }

    @Test
    void isOnlyUsedDuringAReload() throws IOException {
        byte[] sample = samples().get(0);
        fill(List.of(sample));
        var cache = new AtlasPixelCache(game);
        var failure = new IllegalArgumentException("simulated");
        var thrown = assertThrows(
                IllegalArgumentException.class,
                () -> cache.during(() -> {
                    throw failure;
                }));
        assertSame(failure, thrown);
        check(AtlasPixelCache.read(new ByteArrayInputStream(sample), this::original), sample);
        assertEquals(1, decodes);
    }
}
