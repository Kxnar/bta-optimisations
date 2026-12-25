package dev.kxnar.bta;

import dev.kxnar.bta.texture.AtlasPixelCache;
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
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import javax.imageio.ImageIO;

final class AtlasTests {
    private static int decodes;

    private static BufferedImage original(InputStream stream) throws IOException {
        decodes++;
        try (stream) {
            return ImageIO.read(stream);
        }
    }

    private static BufferedImage read(AtlasPixelCache session, byte[] encoded) throws IOException {
        var stream = new ByteArrayInputStream(encoded) {
            int closes;

            @Override
            public void close() {
                ++closes;
            }
        };
        try {
            return session.decode(stream, AtlasTests::original);
        } finally {
            assert stream.closes == 1;
        }
    }

    private static byte[] png(int type, long seed) throws IOException {
        BufferedImage image = new BufferedImage(21, 37, type);
        var rng = new Random(seed);
        for (int y = 0; y < 37; y++)
            for (int x = 0; x < 21; x++) image.setRGB(x, y, x == 0 ? rng.nextInt() & 0xffffff : rng.nextInt());
        var body = new ByteArrayOutputStream();
        assert ImageIO.write(image, "png", body);
        return body.toByteArray();
    }

    private static void check(BufferedImage image, byte[] encoded) throws IOException {
        var expected = ImageIO.read(new ByteArrayInputStream(encoded));
        assert Arrays.equals(expected.getRGB(0, 0, 21, 37, null, 0, 21), image.getRGB(0, 0, 21, 37, null, 0, 21));
    }

    static void run() throws Exception {
        var game = Files.createTempDirectory("atlas-test-");
        try {
            assert AtlasPixelCache.supported();
            Path file = game.resolve(".bta-optimisations/atlas-v1.bin");
            var cold = new AtlasPixelCache(game);
            List<byte[]> samples = new ArrayList<>();
            for (int type : new int[] {
                BufferedImage.TYPE_INT_ARGB,
                BufferedImage.TYPE_3BYTE_BGR,
                BufferedImage.TYPE_BYTE_INDEXED,
                BufferedImage.TYPE_BYTE_BINARY,
                BufferedImage.TYPE_USHORT_GRAY
            }) {
                var sample = png(type, 845);
                samples.add(sample);
                var image = read(cold, sample);
                image.setRGB(0, 0, -1);
                check(read(cold, sample), sample);
            }
            assert decodes == samples.size();
            cold.finish(false);
            assert !Files.exists(file);
            cold.finish(true);
            var published = Files.readAllBytes(file);
            var warm = new AtlasPixelCache(game);
            Collections.reverse(samples);
            for (var sample : samples) check(read(warm, sample), sample);
            assert decodes == samples.size();
            warm.finish(true);
            assert Arrays.equals(published, Files.readAllBytes(file));
            var replaced = png(BufferedImage.TYPE_INT_ARGB, 846);
            check(read(warm, replaced), replaced);
            assert decodes == samples.size() + 1;
            warm.finish(false);
            assert Arrays.equals(published, Files.readAllBytes(file));
            var corrupt = published.clone();
            corrupt[corrupt.length / 2] ^= 7;
            for (var broken : List.of(corrupt, new byte[0], Arrays.copyOf(published, published.length - 1))) {
                Files.write(file, broken);
                var fallback = new AtlasPixelCache(game);
                int before = decodes;
                check(read(fallback, samples.get(0)), samples.get(0));
                assert decodes == before + 1;
                fallback.finish(true);
                check(read(new AtlasPixelCache(game), samples.get(0)), samples.get(0));
                assert decodes == before + 1;
            }
            var only = new AtlasPixelCache(game);
            var bytes = samples.get(0);
            int before = decodes;
            check(
                    only.decode(
                            new ByteArrayInputStream(bytes) {
                                public int available() {
                                    return 1;
                                }
                            },
                            AtlasTests::original),
                    bytes);
            assert decodes == before;
            byte[] huge = Arrays.copyOf(bytes, 140000);
            check(read(only, huge), bytes);
            assert read(only, new byte[] {1, 2, 3}) == null;
            assert read(only, new byte[] {1, 2, 3}) == null;
            assert decodes == before + 3;
            var sentinel = Files.writeString(game.resolve("untouched"), "test");
            Files.delete(file);
            Files.createSymbolicLink(file, sentinel);
            var link = new AtlasPixelCache(game);
            check(read(link, bytes), bytes);
            link.finish(true);
            assert Files.isSymbolicLink(file) && Files.readString(sentinel).equals("test");
            Files.delete(file);
            try {
                only.during(() -> {
                    throw new IllegalArgumentException("simulated");
                });
            } catch (IllegalArgumentException expected) {
                assert expected.getMessage().equals("simulated");
            }
            before = decodes;
            check(AtlasPixelCache.read(new ByteArrayInputStream(bytes), AtlasTests::original), bytes);
            assert decodes == before + 1;
            System.out.println(
                    "Cold and warm pixels, replacement, failed reload, corruption, symlinks and image lifetime passed");
        } finally {
            try (var paths = Files.walk(game)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }
}
