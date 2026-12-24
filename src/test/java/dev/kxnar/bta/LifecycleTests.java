package dev.kxnar.bta;

import dev.kxnar.bta.cache.CacheFile;
import dev.kxnar.bta.save.MetadataReceipt;
import dev.kxnar.bta.save.SaveProgress;
import dev.kxnar.bta.save.WorldCloser;
import dev.kxnar.bta.save.WriteFence;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
import net.minecraft.core.world.ProgressListener;
import net.minecraft.core.world.save.LevelStorage;

final class LifecycleTests {
    private static void receipt(Path dir) throws Exception {
        var locked = new AtomicBoolean(true);
        var type = LevelStorage.class;
        var storage = (LevelStorage)
                Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
                    if (!method.getName().equals("checkSessionLock")) throw new AssertionError(method);
                    if (!locked.get()) throw new IllegalStateException("changed session");
                    return null;
                });
        var level = Files.createFile(dir.resolve("level.dat")).toFile();
        var dimension = Files.createFile(dir.resolve("dimension.dat")).toFile();
        var player = Files.createFile(dir.resolve("player.dat")).toFile();
        var region = Files.createDirectories(dir.resolve("region")).resolve("r.-2.1.mcr");
        Files.write(region, new byte[] {12, 4});
        var incomplete = new MetadataReceipt(storage, 1);
        incomplete.renamed(level, true);
        incomplete.renamed(dimension, true);
        incomplete.renamed(player, false);
        long before = WorldCloser.lastForced();
        try {
            incomplete.publish();
            throw new AssertionError("missed failed rename");
        } catch (IOException expected) {
            assert expected.getMessage().contains("2 of 3");
        }
        assert WorldCloser.lastForced() == before;
        var complete = new MetadataReceipt(storage, 1);
        complete.renamed(level, true);
        complete.renamed(dimension, true);
        complete.renamed(player, true);
        complete.region(dir.toFile(), -33, 32);
        complete.region(dir.toFile(), -64, 63);
        complete.publish();
        long published = WorldCloser.lastForced();
        assert published != before && Files.size(region) == 2;
        locked.set(false);
        try {
            complete.publish();
            throw new AssertionError("accepted a new session");
        } catch (IllegalStateException expected) {
            assert expected.getMessage().equals("changed session");
        }
        locked.set(true);
        Files.delete(region);
        try {
            complete.publish();
            throw new AssertionError("created missing region");
        } catch (NoSuchFileException expected) {
        }
        Files.createSymbolicLink(region, level.toPath());
        try {
            complete.publish();
            throw new AssertionError("followed region symlink");
        } catch (IOException expected) {
        }
        assert WorldCloser.lastForced() == published;
        System.out.println(
                "Signed region paths, missing files, failed rename, session change and force receipts passed");
    }

    static void run() throws Exception {
        var dir = Files.createTempDirectory(Path.of(".").toAbsolutePath(), "prepared-file-");
        try {
            if (System.getProperty("os.name").equals("Linux")) receipt(dir);
            byte[] raw = {1, 2, 3}, result = {4, 5, 6};
            var cache = new CacheFile(dir, false, "trial", raw);
            assert cache.read() == null;
            cache.write(result);
            assert Arrays.equals(result, cache.read());
            assert new CacheFile(dir, false, "changed", raw).read() == null;
            assert new CacheFile(dir, false, "trial", new byte[] {3, 2, 1}).read() == null;
            var folder = dir.resolve(".bta-optimisations");
            Path target;
            try (var files = Files.list(folder)) {
                target = files.findFirst().orElseThrow();
            }
            byte[] bytes = Files.readAllBytes(target);
            for (int i : new int[] {0, 4, 36, 40, 44}) {
                bytes[i] ^= 1;
                Files.write(target, bytes);
                assert cache.read() == null;
                bytes[i] ^= 1;
            }
            Files.write(target, Arrays.copyOf(bytes, bytes.length - 1));
            assert cache.read() == null;
            Files.write(target, Arrays.copyOf(bytes, bytes.length + 1));
            assert cache.read() == null;
            cache.write(result);
            cache.write(new byte[(2 << 20) + 1]);
            assert Arrays.equals(result, cache.read());
            Files.move(target, dir.resolve("original"));
            Files.createSymbolicLink(target, dir.resolve("original"));
            cache.write(new byte[] {99});
            assert cache.read() == null && Files.isSymbolicLink(target);
        } finally {
            try (var files = Files.walk(dir)) {
                for (var file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
        var events = new ArrayList<String>();
        var visible = new ProgressListener() {
            public void progressStart(String title) {
                events.add(title);
            }

            public void progressStage(String stage) {
                events.add(stage);
            }

            public void progressStagePercentage(int n) {
                events.add("" + n);
            }

            public void progressStop() {
                events.add("stop");
            }
        };
        long start = System.nanoTime() + 1_000_000_000L;
        var quick = new SaveProgress(visible, start);
        quick.progressStart("save");
        quick.progressStage("chunks");
        quick.progressStagePercentage(50);
        quick.progressStop();
        assert events.equals(List.of("save", "stop"));
        events.clear();
        var slow = new SaveProgress(visible, start);
        slow.progressStart("save");
        slow.progressStage("chunks");
        slow.refresh(start + 20_000_000L);
        slow.progressStagePercentage(20);
        slow.show();
        slow.progressStop();
        assert events.equals(List.of("save", "chunks", "20", "stop"));
        var fence = new WriteFence();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var values = new ArrayList<Integer>();
        fence.submit(() -> {
            entered.countDown();
            release.await();
        });
        assert entered.await(5, TimeUnit.SECONDS);
        for (int i = 0; i < 63; i++) {
            int value = i;
            fence.submit(() -> values.add(value));
        }
        var interrupted = new AtomicBoolean();
        var opener = new Thread(() -> {
            Thread.currentThread().interrupt();
            fence.await();
            interrupted.set(Thread.currentThread().isInterrupted());
        });
        opener.start();
        opener.join(30);
        assert opener.isAlive() && fence.busy() && values.isEmpty();
        release.countDown();
        opener.join(5000);
        assert !opener.isAlive() && interrupted.get() && !fence.busy();
        assert values.equals(IntStream.range(0, 63).boxed().toList());
        var failure = new IOException("injected write failure");
        fence.submit(() -> {
            throw failure;
        });
        for (int i = 0; i < 2; i++) {
            try {
                fence.await();
                throw new AssertionError("lost write error");
            } catch (IllegalStateException expected) {
                assert expected.getCause() == failure;
            }
        }
        System.out.println("Prepared file integrity, FIFO, interrupted wait and latched failure passed");
    }
}
