package btaoptimisations.save;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.world.save.LevelStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** Waiting until everything of a save is on the disk. */
@EnabledOnOs(OS.LINUX)
class WrittenFilesTest {
    @TempDir
    Path folder;

    private final AtomicBoolean ourSession = new AtomicBoolean(true);
    private LevelStorage storage;
    private File level, dimension, player;
    private Path region;

    @BeforeEach
    void makeSave() throws IOException {
        var type = LevelStorage.class;
        storage = (LevelStorage)
                Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
                    assertEquals("checkSessionLock", method.getName());
                    if (!ourSession.get()) throw new IllegalStateException("changed session");
                    return null;
                });
        level = Files.createFile(folder.resolve("level.dat")).toFile();
        dimension = Files.createFile(folder.resolve("dimension.dat")).toFile();
        player = Files.createFile(folder.resolve("player.dat")).toFile();
        region = Files.createDirectories(folder.resolve("region")).resolve("r.-2.1.mcr");
        Files.write(region, new byte[] {12, 4});
    }

    /** For a save that went well and touched one region file. */
    private WrittenFiles complete() throws IOException {
        var files = new WrittenFiles(storage, 1);
        files.addRenamed(level, true);
        files.addRenamed(dimension, true);
        files.addRenamed(player, true);
        files.addRegion(folder.toFile(), -33, 32);
        files.addRegion(folder.toFile(), -64, 63);
        return files;
    }

    @Test
    void forcesFilesWithoutChangingThem() throws IOException {
        complete().run();
        assertEquals(2, Files.size(region));
    }

    @Test
    void failsIfAFileCouldNotBeRenamed() throws IOException {
        var files = new WrittenFiles(storage, 1);
        files.addRenamed(level, true);
        files.addRenamed(dimension, true);
        files.addRenamed(player, false);
        assertFails(IOException.class, files, "2 of 3");
    }

    @Test
    void failsIfAnotherSessionHasTheWorld() throws IOException {
        var files = complete();
        ourSession.set(false);
        assertFails(IllegalStateException.class, files, "changed session");
    }

    @Test
    void doesNotCreateAMissingRegion() throws IOException {
        var files = complete();
        Files.delete(region);
        assertFails(NoSuchFileException.class, files, "");
    }

    @Test
    void doesNotFollowALink() throws IOException {
        var files = complete();
        Files.delete(region);
        Files.createSymbolicLink(region, level.toPath());
        assertFails(IOException.class, files, "");
    }

    private static void assertFails(Class<? extends Exception> type, WrittenFiles files, String message) {
        Exception failure = assertThrows(type, files::run);
        assertTrue(failure.getMessage().contains(message));
    }
}
