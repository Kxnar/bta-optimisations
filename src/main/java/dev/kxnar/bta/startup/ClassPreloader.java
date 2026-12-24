package dev.kxnar.bta.startup;

import dev.kxnar.bta.threads.HelperThread;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Has Java read the classes that a world uses while the title screen is up. It does so when
 * something first needs one, which takes milliseconds in the middle of a tick: for the first
 * drop of lava, the first creature of a kind or the first chest that opens. They are only read
 * and checked. What they do when they are first used still happens then.
 */
public final class ClassPreloader {
    private ClassPreloader() {}

    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.classes");
    /** Most likely to come up first. Packages with all that is below them. */
    private static final String[] GAME = {
        "client/render/particle",
        "client/render/entity",
        "client/render/tileentity",
        "client/render",
        "core/entity",
        "core/block",
        "core/world",
        "core/item",
        "core/enums",
        "core/util",
        "client/sound",
        "client/entity",
        "client/gui/hud",
        "client/gui/container",
        "client/world"
    };

    private static volatile boolean over;
    private static int read, failed;
    private static long nanos;

    public static void begin() {
        if (OFF || over) return;
        var thread = HelperThread.factory("BTA class loading").newThread(ClassPreloader::run);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    /** A world opens and needs the processor, or the game thread may need the same class. */
    public static void end() {
        over = true;
    }

    private static void run() {
        long start = System.nanoTime();
        for (String part : GAME) read("minecraft", "net/minecraft/" + part);
        read("btaoptimisations", "dev/kxnar/bta");
        nanos = System.nanoTime() - start;
    }

    private static void read(String mod, String folder) {
        var container = FabricLoader.getInstance().getModContainer(mod);
        if (container.isEmpty()) return;
        var names = new ArrayList<String>();
        for (Path root : container.get().getRootPaths()) {
            Path top = root.resolve(folder);
            if (!Files.isDirectory(top)) continue;
            try (var files = Files.walk(top)) {
                files.forEach(file -> {
                    String name = root.relativize(file).toString();
                    // The code of mixins cannot be loaded as such.
                    if (name.endsWith(".class") && !name.contains("mixin"))
                        names.add(name.substring(0, name.length() - 6)
                                .replace('/', '.')
                                .replace('\\', '.'));
                });
            } catch (IOException | UncheckedIOException ignored) {
                /* they load when they are needed */
            }
        }
        for (String name : names) {
            if (over) return;
            try {
                // Java checks a class before it lists what is in it.
                Class.forName(name, false, ClassPreloader.class.getClassLoader())
                        .getDeclaredConstructors();
                read++;
            } catch (Throwable other) {
                // Something for a mod that is not here. Whoever uses it will see the error.
                failed++;
            }
        }
    }

    public static String stats() {
        return "CLASSES read=" + read + " failed=" + failed + " ms=" + nanos / 1000000;
    }
}
