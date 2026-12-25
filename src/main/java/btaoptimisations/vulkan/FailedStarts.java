package btaoptimisations.vulkan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Counts how many times in a row the game has started with Vulkan and never shown a picture. A driver that kills the
 * process must not do so at every start, so after some of those the game goes back to OpenGL. The number is in a file,
 * which goes away with the first picture.
 */
final class FailedStarts {
    private FailedStarts() {}

    static final int MAX_IN_A_ROW = 2;

    private static boolean isOver;

    static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("btaoptimisations.vulkan-starting");
    }

    static int count() {
        try {
            return Files.exists(file())
                    ? Integer.parseInt(Files.readString(file()).trim())
                    : 0;
        } catch (IOException | NumberFormatException unreadable) {
            return 0;
        }
    }

    /** Counts this start as a failed one until {@link #hasShownPicture}. */
    static void starting() {
        try {
            Files.writeString(file(), Integer.toString(count() + 1));
        } catch (IOException e) {
            System.out.println("[BTA Optimisations] Cannot write " + file() + ": " + e);
        }
    }

    static void hasShownPicture() {
        if (isOver) return;
        isOver = true;
        try {
            Files.deleteIfExists(file());
        } catch (IOException e) {
            System.out.println("[BTA Optimisations] Cannot delete " + file() + ": " + e);
        }
    }
}
