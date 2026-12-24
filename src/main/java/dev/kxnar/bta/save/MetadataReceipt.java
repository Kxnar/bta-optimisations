package dev.kxnar.bta.save;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashSet;
import java.util.Set;
import net.minecraft.core.world.save.LevelStorage;

/** Transferred under the save lock, then submitted once behind the final
 * region writes. No open descriptors survive a successful receipt. */
public final class MetadataReceipt implements WriteFence.Write {
    private final LevelStorage storage;
    private final Set<Path> files = new LinkedHashSet<>();
    private int metadata;
    private final int expected;

    public MetadataReceipt(LevelStorage storage, int players) {
        this.storage = storage;
        expected = 2 + players;
    }

    public void renamed(File target, boolean ok) {
        if (ok) {
            files.add(target.toPath());
            metadata++;
        }
    }

    public void region(File folder, int x, int z) {
        files.add(folder.toPath().resolve("region").resolve("r." + (x >> 5) + "." + (z >> 5) + ".mcr"));
    }

    static void force(Path path, boolean directory) throws IOException {
        try (var channel = FileChannel.open(
                path, directory ? StandardOpenOption.READ : StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            channel.force(true);
        }
    }

    @Override
    public void publish() throws IOException {
        storage.checkSessionLock();
        Set<Path> parents = new LinkedHashSet<>();
        IOException failure = metadata == expected
                ? null
                : new IOException("Missing final metadata publication: " + metadata + " of " + expected);
        for (Path path : files) {
            try {
                force(path, false);
                parents.add(path.getParent());
            } catch (IOException problem) {
                if (failure == null) failure = problem;
                else failure.addSuppressed(problem);
            }
        }
        for (Path parent : parents) {
            try {
                force(parent, true);
            } catch (IOException problem) {
                if (failure == null) failure = problem;
                else failure.addSuppressed(problem);
            }
        }
        if (failure != null) throw failure;
        WorldCloser.forced(System.nanoTime());
    }
}
