package btaoptimisations.texture;

import java.io.Closeable;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.Map;

/**
 * Keeps the archive with BTA's textures open while BTA looks for images in it. BTA opens and closes it again for each
 * folder, and every time Java has to read its complete table of contents.
 */
public final class TexturePackArchive implements Closeable {
    private static final ThreadLocal<TexturePackArchive> CURRENT = new ThreadLocal<>();

    private FileSystem files;
    /** Where the archive is, as in the first half of {@code file:/folder/bta.jar!/assets}. */
    private String location;

    private TexturePackArchive() {
        CURRENT.set(this);
    }

    /** Keeps archives open on this thread until the result is closed. Does nothing if that is already the case. */
    public static Closeable begin() {
        return CURRENT.get() != null ? () -> {} : new TexturePackArchive();
    }

    /** To be called in place of {@link FileSystems#newFileSystem(URI, Map)}. */
    public static FileSystem open(URI uri, Map<String, ?> options) throws IOException {
        var archive = CURRENT.get();
        String text = uri.getRawSchemeSpecificPart();
        int end = text.indexOf("!/");
        if (archive == null || end < 0 || !text.startsWith("file:") || !options.isEmpty())
            return FileSystems.newFileSystem(uri, options);
        String location = text.substring(0, end);
        if (location.equals(archive.location)) return archive.files;
        if (archive.files != null || isOpen(uri)) return FileSystems.newFileSystem(uri, options);
        archive.location = location;
        return archive.files = FileSystems.newFileSystem(Path.of(URI.create(location)), options);
    }

    /** Whether somebody else has it open. Then Java refuses to open it by its URI, and BTA handles that. */
    private static boolean isOpen(URI uri) {
        try {
            FileSystems.getFileSystem(uri);
            return true;
        } catch (FileSystemNotFoundException no) {
            return false;
        }
    }

    /** To be called in place of {@code files.close()}. */
    public static void close(FileSystem files) throws IOException {
        var archive = CURRENT.get();
        if (archive == null || files != archive.files) files.close();
    }

    @Override
    public void close() throws IOException {
        CURRENT.remove();
        if (files != null) files.close();
    }
}
