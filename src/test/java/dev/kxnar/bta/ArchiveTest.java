package dev.kxnar.bta;

import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.util.Map;
import java.util.zip.*;

final class ArchiveTest {
    private static void replace(Path archive, String file) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(new ZipEntry("textures/" + file));
            zip.write(42);
            zip.closeEntry();
        }
    }

    static void run() throws IOException {
        Path archive = Files.createTempFile("textures #", ".jar");
        URI uri = URI.create("jar:" + archive.toUri() + "!/textures/");
        try {
            replace(archive, "first.png");
            FileSystem original;
            try (var walk = new ArchiveWalk()) {
                original = ArchiveWalk.open(uri, Map.of());
                assert Files.exists(original.getPath("/textures/first.png"));
                ArchiveWalk.release(original);
                try (var nested = new ArchiveWalk()) {
                    var inner = ArchiveWalk.open(uri, Map.of());
                    assert original != inner;
                    assert Files.exists(inner.getPath("/textures/first.png"));
                    ArchiveWalk.release(inner);
                }
                assert original.isOpen();
                assert original == ArchiveWalk.open(uri, Map.of());
            }
            assert !original.isOpen();
            replace(archive, "second.png");
            try (var walk = new ArchiveWalk()) {
                var next = ArchiveWalk.open(uri, Map.of());
                assert Files.exists(next.getPath("/textures/second.png"));
                assert !Files.exists(next.getPath("/textures/first.png"));
            }
            try (var mounted = FileSystems.newFileSystem(uri, Map.of());
                    var walk = new ArchiveWalk()) {
                try {
                    ArchiveWalk.open(uri, Map.of());
                    throw new AssertionError("Unexpectedly shadowed an existing mount");
                } catch (FileSystemAlreadyExistsException expected) {
                    assert mounted.isOpen();
                }
            }
            try (var ordinary = ArchiveWalk.open(uri, Map.of())) {
                ArchiveWalk.release(ordinary);
                assert !ordinary.isOpen();
            }
            Files.delete(archive);
            try (var walk = new ArchiveWalk()) {
                try {
                    ArchiveWalk.open(uri, Map.of());
                    throw new AssertionError("Read a deleted archive");
                } catch (NoSuchFileException expected) {
                    // The filesystem provider, not cached state, decides the outcome.
                }
            }
        } finally {
            Files.deleteIfExists(archive);
        }
    }
}
