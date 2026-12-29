package dev.kxnar.bta;

import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;
import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.AnnotatedElementContext;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.io.TempDirFactory;

/** Use the native filesystem unless Windows prevents the test from creating symbolic links. */
public final class LinkTestDirectory implements TempDirFactory {
    private FileSystem fallback;

    @Override
    public Path createTempDirectory(AnnotatedElementContext element, ExtensionContext context) throws IOException {
        Path dir = Files.createTempDirectory("link-test-");
        if (OS.current() != OS.WINDOWS) return dir;
        Path probe = dir.resolve("probe");
        try {
            Files.createSymbolicLink(probe, dir.resolve("target"));
        } catch (FileSystemException denied) {
            Files.delete(dir);
            fallback = Jimfs.newFileSystem(Configuration.windows());
            return Files.createDirectory(fallback.getPath("C:\\game"));
        }
        Files.delete(probe);
        return dir;
    }

    @Override
    public void close() throws IOException {
        if (fallback != null) fallback.close();
    }
}
