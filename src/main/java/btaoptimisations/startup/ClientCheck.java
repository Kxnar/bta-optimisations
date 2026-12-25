package btaoptimisations.startup;

import btaoptimisations.threads.HelperThread;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

/**
 * Checks that the game is exactly the version that our patches were written for.
 *
 * <p>{@code targets.properties} has the SHA-256 of every class that a patch changes or relies on, and
 * {@code ./gradlew hashClient} writes that file. A hash of the whole jar would not work, because Prism merges BTA with the
 * original Beta client.
 */
final class ClientCheck {
    private static final int THREADS = 4;

    private final List<FutureTask<String>> parts = new ArrayList<>();
    final int classCount;

    /**
     * Starts checking on other threads. Mixin holds a lock at this point, and only this thread can load classes of the mod.
     * So if the other threads need one of our classes, use it here first, or the game hangs.
     */
    ClientCheck() throws IOException {
        var hashes = new Properties();
        try (InputStream file = getClass().getResourceAsStream("targets.properties")) {
            hashes.load(Objects.requireNonNull(file));
        }
        var paths = new ArrayList<>(hashes.stringPropertyNames());
        classCount = paths.size();
        int step = classCount / THREADS + 1;
        for (int from = 0; from < classCount; from += step) {
            List<String> part = paths.subList(from, Math.min(classCount, from + step));
            var check = new FutureTask<>(() -> firstDifferent(part, hashes));
            parts.add(check);
            HelperThread.factory("BTA startup check").newThread(check).start();
        }
    }

    private static String firstDifferent(List<String> paths, Properties hashes)
            throws IOException, NoSuchAlgorithmException {
        var digest = MessageDigest.getInstance("SHA-256");
        for (String path : paths)
            try (InputStream in = ClientCheck.class.getResourceAsStream("/" + path)) {
                if (in == null) return path;
                String hash = HexFormat.of().formatHex(digest.digest(in.readAllBytes()));
                if (!hash.equals(hashes.getProperty(path))) return path;
            }
        return null;
    }

    /** Waits for the result. Returns the name of a class that is different, or null if this is the right version. */
    String differentClass() throws ExecutionException, InterruptedException {
        String different = null;
        for (var part : parts) if (part.get() != null) different = part.get();
        return different;
    }
}
