package dev.kxnar.bta.texture;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.Map;

/** One private zip directory per outer recursive enumeration. Never cache paths or images. */
public final class TexturePackArchive implements AutoCloseable {
    private static final ThreadLocal<TexturePackArchive> CURRENT = new ThreadLocal<>();
    private static final AutoCloseable NOOP = () -> {};
    private final TexturePackArchive previous = CURRENT.get();
    private FileSystem archive;
    private String root;

    public TexturePackArchive() {
        CURRENT.set(this);
    }

    /** Reuse an active outer walk if present, otherwise open a new scope. */
    public static AutoCloseable join() {
        return CURRENT.get() != null ? NOOP : new TexturePackArchive();
    }

    public static FileSystem open(URI uri, Map<String, ?> options) throws IOException {
        TexturePackArchive walk = CURRENT.get();
        String raw = uri.getRawSchemeSpecificPart();
        int end = raw.indexOf("!/");
        if (walk != null && end > 0 && raw.startsWith("file:") && options.isEmpty()) {
            String key = raw.substring(0, end);
            if (key.equals(walk.root)) return walk.archive;
            if (walk.archive == null) {
                // Keep stock behaviour if another caller already owns the URI.
                try {
                    FileSystems.getFileSystem(uri);
                } catch (FileSystemNotFoundException absent) {
                    // Path overload does not leave a registered FS between recursive calls.
                    walk.archive = FileSystems.newFileSystem(Path.of(URI.create(key)), options);
                    walk.root = key;
                    return walk.archive;
                }
            }
        }
        return FileSystems.newFileSystem(uri, options);
    }

    public static void release(FileSystem files) throws IOException {
        TexturePackArchive walk = CURRENT.get();
        if (walk == null || files != walk.archive) files.close();
    }

    public void close() throws IOException {
        if (previous == null) CURRENT.remove();
        else CURRENT.set(previous);
        if (archive != null) archive.close();
    }
}
