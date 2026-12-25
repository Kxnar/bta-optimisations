package dev.kxnar.bta.ui;

import java.io.File;
import java.io.IOException;
import java.util.zip.ZipFile;

/** Only the active manifest scan owns unselected ZIPs. A matched Language closes its own ZIP. */
public final class LanguageArchives implements AutoCloseable {
    private static final ThreadLocal<LanguageArchives> CURRENT = new ThreadLocal<>();
    private final LanguageArchives parent = CURRENT.get();
    private ZipFile open;

    public LanguageArchives() {
        CURRENT.set(this);
    }

    public static ZipFile read(File file) throws IOException {
        LanguageArchives scope = CURRENT.get();
        if (scope == null) return new ZipFile(file);
        scope.release();
        return scope.open = new ZipFile(file);
    }

    private void release() {
        if (open == null) return;
        try {
            open.close();
        } catch (IOException ignored) {
            /* No caller relied on closing a skipped manifest. */
        } finally {
            open = null;
        }
    }

    @Override
    public void close() {
        try {
            release();
        } finally {
            if (parent == null) CURRENT.remove();
            else CURRENT.set(parent);
        }
    }
}
