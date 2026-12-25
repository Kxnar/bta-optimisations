package dev.kxnar.bta.texture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A texture pack stays open while it is loaded, and must be read again after that. */
class TexturePackArchiveTest {
    @TempDir
    Path folder;

    private Path archive;
    private URI uri;

    @BeforeEach
    void makeArchive() throws IOException {
        // The name needs escaping in a URI.
        archive = folder.resolve("textures #.jar");
        uri = URI.create("jar:" + archive.toUri() + "!/textures/");
        replace(archive, "first.png");
    }

    /** Writes an archive that has this file alone. */
    private static void replace(Path archive, String file) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(new ZipEntry("textures/" + file));
            zip.write(42);
            zip.closeEntry();
        }
    }

    @Test
    void staysOpenUntilTheWalkEnds() throws IOException {
        FileSystem original;
        try (var walk = new TexturePackArchive()) {
            original = TexturePackArchive.open(uri, Map.of());
            assertTrue(Files.exists(original.getPath("/textures/first.png")));
            TexturePackArchive.release(original);
            assertTrue(original.isOpen());
            assertSame(original, TexturePackArchive.open(uri, Map.of()));
        }
        assertFalse(original.isOpen());
    }

    @Test
    void aWalkInsideAnotherOpensItsOwn() throws IOException {
        try (var walk = new TexturePackArchive()) {
            FileSystem original = TexturePackArchive.open(uri, Map.of());
            TexturePackArchive.release(original);
            try (var nested = new TexturePackArchive()) {
                FileSystem inner = TexturePackArchive.open(uri, Map.of());
                assertNotSame(original, inner);
                assertTrue(Files.exists(inner.getPath("/textures/first.png")));
                TexturePackArchive.release(inner);
            }
            assertTrue(original.isOpen());
        }
    }

    @Test
    void theNextWalkSeesAChangedFile() throws IOException {
        try (var walk = new TexturePackArchive()) {
            TexturePackArchive.release(TexturePackArchive.open(uri, Map.of()));
        }
        replace(archive, "second.png");
        try (var walk = new TexturePackArchive()) {
            FileSystem next = TexturePackArchive.open(uri, Map.of());
            assertTrue(Files.exists(next.getPath("/textures/second.png")));
            assertFalse(Files.exists(next.getPath("/textures/first.png")));
        }
    }

    @Test
    void failsLikeJavaIfItIsAlreadyOpen() throws IOException {
        try (var mounted = FileSystems.newFileSystem(uri, Map.of());
                var walk = new TexturePackArchive()) {
            assertThrows(FileSystemAlreadyExistsException.class, () -> TexturePackArchive.open(uri, Map.of()));
            assertTrue(mounted.isOpen());
        }
    }

    @Test
    void failsLikeJavaIfItIsGone() throws IOException {
        Files.delete(archive);
        try (var walk = new TexturePackArchive()) {
            assertThrows(NoSuchFileException.class, () -> TexturePackArchive.open(uri, Map.of()));
        }
    }

    @Test
    void outsideOfAWalkItClosesAtOnce() throws IOException {
        FileSystem ordinary = TexturePackArchive.open(uri, Map.of());
        TexturePackArchive.release(ordinary);
        assertFalse(ordinary.isOpen());
    }
}
