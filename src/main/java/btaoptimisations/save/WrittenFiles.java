package btaoptimisations.save;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashSet;
import java.util.Set;
import net.minecraft.core.world.save.LevelStorage;

/**
 * Remembers which files the last save of a world has written. At the end it tells the system to really put them on the disk
 * (fsync), and the folders that they are in as well, because otherwise a power failure could undo the renaming.
 */
public final class WrittenFiles implements BackgroundWrites.Write {
    private final LevelStorage storage;
    private final Set<Path> files = new LinkedHashSet<>();
    /** The level, the dimension and each player. BTA writes these to temporary files and renames them. */
    private final int expectedRenames;

    private int renames;

    public WrittenFiles(LevelStorage storage, int players) {
        this.storage = storage;
        expectedRenames = 2 + players;
    }

    public void addRenamed(File file, boolean successful) {
        if (!successful) return;
        files.add(file.toPath());
        renames++;
    }

    /** Adds the region file of a chunk. */
    public void addRegion(File world, int chunkX, int chunkZ) {
        String name = "r." + (chunkX >> 5) + "." + (chunkZ >> 5) + ".mcr";
        files.add(world.toPath().resolve("region").resolve(name));
    }

    /** Goes on after a failure, and throws it at the end. */
    @Override
    public void run() throws IOException {
        storage.checkSessionLock();
        IOException failure = null;
        if (renames != expectedRenames)
            failure = new IOException("Only " + renames + " of " + expectedRenames + " files were saved");
        Set<Path> folders = new LinkedHashSet<>();
        for (Path file : files) {
            try {
                force(file, StandardOpenOption.WRITE);
                folders.add(file.getParent());
            } catch (IOException e) {
                failure = add(failure, e);
            }
        }
        for (Path folder : folders) {
            try {
                force(folder, StandardOpenOption.READ);
            } catch (IOException e) {
                failure = add(failure, e);
            }
        }
        if (failure != null) throw failure;
    }

    private static void force(Path path, StandardOpenOption access) throws IOException {
        try (var channel = FileChannel.open(path, access, LinkOption.NOFOLLOW_LINKS)) {
            channel.force(true);
        }
    }

    private static IOException add(IOException first, IOException next) {
        if (first == null) return next;
        first.addSuppressed(next);
        return first;
    }
}
