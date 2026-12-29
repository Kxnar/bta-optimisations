package dev.kxnar.bta.cache;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.kxnar.bta.LinkTestDirectory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A small file that keeps a result between sessions, as long as what it was made from is the same. */
class CacheFileTest {
    private static final CacheFile.Kind KIND = CacheFile.Kind.COLOURS;
    private static final byte[] SOURCE = {1, 2, 3}, RESULT = {4, 5, 6};

    @TempDir
    Path game;

    private CacheFile cache;

    @BeforeEach
    void make() {
        cache = new CacheFile(game, KIND, "trial", SOURCE);
    }

    private Path file() throws IOException {
        try (var files = Files.list(game.resolve(".bta-optimisations"))) {
            return files.findFirst().orElseThrow();
        }
    }

    @Test
    void givesBackWhatWasWritten() {
        assertNull(cache.read());
        cache.write(RESULT);
        assertArrayEquals(RESULT, cache.read());
        assertArrayEquals(RESULT, new CacheFile(game, KIND, "trial", SOURCE).read());
    }

    @Test
    void anotherSourceOrPurposeIsAnotherResult() {
        cache.write(RESULT);
        assertNull(new CacheFile(game, KIND, "changed", SOURCE).read());
        assertNull(new CacheFile(game, KIND, "trial", new byte[] {3, 2, 1}).read());
    }

    @Test
    void refusesADamagedFile() throws IOException {
        cache.write(RESULT);
        byte[] bytes = Files.readAllBytes(file());
        for (int i : new int[] {0, 4, 36, 40, 44}) {
            byte[] damaged = bytes.clone();
            damaged[i] ^= 1;
            Files.write(file(), damaged);
            assertNull(cache.read(), "byte " + i);
        }
        for (int length : new int[] {bytes.length - 1, bytes.length + 1}) {
            Files.write(file(), Arrays.copyOf(bytes, length));
            assertNull(cache.read(), length + " bytes");
        }
    }

    @Test
    void doesNotKeepLargeResults() {
        cache.write(RESULT);
        cache.write(new byte[(256 << 10) + 1]);
        assertArrayEquals(RESULT, cache.read());
    }

    @Test
    void doesNotFollowALink(@TempDir(factory = LinkTestDirectory.class) Path directory) throws IOException {
        game = directory;
        make();
        cache.write(RESULT);
        Path file = file(), original = game.resolve("original");
        Files.move(file, original);
        Files.createSymbolicLink(file, original);
        cache.write(new byte[] {99});
        assertNull(cache.read());
        assertTrue(Files.isSymbolicLink(file));
    }

    @Test
    void theKeyDependsOnEveryNumber() {
        int[] source = new Random(99).ints(4096).toArray();
        byte[] key = keyOf(source);
        assertArrayEquals(key, keyOf(source));
        source[1234] ^= 1;
        assertFalse(Arrays.equals(key, keyOf(source)));
    }

    private byte[] keyOf(int[] source) {
        return new CacheFile(game, KIND, "trial", source).key();
    }
}
