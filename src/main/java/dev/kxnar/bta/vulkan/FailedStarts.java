package dev.kxnar.bta.vulkan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Supplier;
import net.fabricmc.loader.api.FabricLoader;

/** Remembers a driver crash across launches, even when native code terminates the JVM. */
final class FailedStarts {
    private FailedStarts() {}

    private static final String CHECKING = "checking";
    private static final int MAX_IN_A_ROW = 2;

    private static boolean isOver;

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("btaoptimisations.vulkan-starting");
    }

    static String probe(boolean automatic, Supplier<String> check) {
        return probe(file(), automatic, check);
    }

    static String probe(Path file, boolean automatic, Supplier<String> check) {
        String previous = read(file);
        if (automatic) {
            String retry = ". Delete " + file + " to try again";
            if (CHECKING.equals(previous)) return "the game stopped while checking Vulkan support" + retry;
            if (count(previous) >= MAX_IN_A_ROW)
                return "Vulkan did not get as far as a picture " + previous + " times" + retry;
        }

        // A native crash skips finally. An unsupported device or a Java exception must leave the old count alone.
        write(file, CHECKING);
        try {
            return check.get();
        } finally {
            write(file, previous);
        }
    }

    private static String read(Path file) {
        try {
            return Files.exists(file) ? Files.readString(file).trim() : "";
        } catch (IOException unreadable) {
            return "";
        }
    }

    private static int count(String value) {
        try {
            return value.isEmpty() ? 0 : Integer.parseInt(value);
        } catch (NumberFormatException unreadable) {
            return 0;
        }
    }

    private static void write(Path file, String value) {
        try {
            if (value.isEmpty()) Files.deleteIfExists(file);
            else Files.writeString(file, value);
        } catch (IOException e) {
            System.out.println("[BTA Optimisations] Cannot update " + file + ": " + e);
        }
    }

    /** Counts this start as a failed one until {@link #hasShownPicture}. */
    static void starting() {
        Path file = file();
        write(file, Integer.toString(count(read(file)) + 1));
    }

    static void hasShownPicture() {
        if (isOver) return;
        isOver = true;
        write(file(), "");
    }
}
