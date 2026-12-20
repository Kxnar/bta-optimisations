package dev.kxnar.bta;

import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.util.Map;

/** One private zip directory per outer recursive enumeration. Never cache paths or images. */
public final class ArchiveWalk implements AutoCloseable {
    private static final ThreadLocal<ArchiveWalk> CURRENT = new ThreadLocal<>();
    private static final AutoCloseable NOOP = () -> {};
    private final ArchiveWalk previous = CURRENT.get();
    private FileSystem archive;
    private String root;

    public ArchiveWalk() {
        CURRENT.set(this);
    }

    /** Reuse an active outer walk if present, otherwise open a new scope. */
    public static AutoCloseable join() {
        return CURRENT.get() != null ? NOOP : new ArchiveWalk();
    }

    public static FileSystem open(URI uri, Map<String, ?> options) throws IOException {
        ArchiveWalk walk = CURRENT.get();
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

    public static void release(FileSystem fs) throws IOException {
        ArchiveWalk walk = CURRENT.get();
        if (walk == null || fs != walk.archive) fs.close();
    }

    public void close() throws IOException {
        if (previous == null) CURRENT.remove();
        else CURRENT.set(previous);
        if (archive != null) archive.close();
    }
}
