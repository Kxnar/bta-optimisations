package dev.kxnar.bta.save;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
class MetadataReceiptTest {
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
    private MetadataReceipt complete() throws IOException {
        var receipt = new MetadataReceipt(storage, 1);
        receipt.renamed(level, true);
        receipt.renamed(dimension, true);
        receipt.renamed(player, true);
        receipt.region(folder.toFile(), -33, 32);
        receipt.region(folder.toFile(), -64, 63);
        return receipt;
    }

    @Test
    void forcesFilesWithoutChangingThem() throws IOException {
        long before = WorldCloser.lastForced();
        complete().publish();
        assertNotEquals(before, WorldCloser.lastForced());
        assertEquals(2, Files.size(region));
    }

    @Test
    void failsIfAFileCouldNotBeRenamed() throws IOException {
        var receipt = new MetadataReceipt(storage, 1);
        receipt.renamed(level, true);
        receipt.renamed(dimension, true);
        receipt.renamed(player, false);
        assertPublishFails(IOException.class, receipt, "2 of 3");
    }

    @Test
    void failsIfAnotherSessionHasTheWorld() throws IOException {
        var receipt = complete();
        ourSession.set(false);
        assertPublishFails(IllegalStateException.class, receipt, "changed session");
    }

    @Test
    void doesNotCreateAMissingRegion() throws IOException {
        var receipt = complete();
        Files.delete(region);
        assertPublishFails(NoSuchFileException.class, receipt, "");
    }

    @Test
    void doesNotFollowALink() throws IOException {
        var receipt = complete();
        Files.delete(region);
        Files.createSymbolicLink(region, level.toPath());
        assertPublishFails(IOException.class, receipt, "");
    }

    private static void assertPublishFails(Class<? extends Exception> type, MetadataReceipt receipt, String message) {
        long before = WorldCloser.lastForced();
        Exception failure = assertThrows(type, receipt::publish);
        assertTrue(failure.getMessage().contains(message));
        assertEquals(before, WorldCloser.lastForced());
    }
}
