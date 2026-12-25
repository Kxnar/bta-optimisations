package btaoptimisations.startup;

import btaoptimisations.threads.HelperThread;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Has Java load the classes that a world needs while the title screen is showing. Java loads a class when something first
 * needs it, and that takes milliseconds in the middle of a tick, for example for the first chest that opens.
 *
 * <p>This only loads and verifies them. It does not run their static initialisers, because their order matters.
 */
public final class ClassPreloader {
    private ClassPreloader() {}

    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.classes");
    /** Includes the packages below these. Those that are needed first come first. */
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

    private static volatile boolean hasEnded;
    private static int loaded, failed;
    private static long nanos;

    public static void begin() {
        if (OFF || hasEnded) return;
        var thread = HelperThread.factory("BTA class loading").newThread(ClassPreloader::run);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    /** To be called before a world opens, because that needs the processor and maybe the same classes. */
    public static void end() {
        hasEnded = true;
    }

    private static void run() {
        long start = System.nanoTime();
        for (String part : GAME) loadAll("minecraft", "net/minecraft/" + part);
        loadAll("btaoptimisations", "btaoptimisations");
        nanos = System.nanoTime() - start;
    }

    private static void loadAll(String mod, String folder) {
        var container = FabricLoader.getInstance().getModContainer(mod);
        if (container.isEmpty()) return;
        var names = new ArrayList<String>();
        for (Path root : container.get().getRootPaths()) {
            Path top = root.resolve(folder);
            if (!Files.isDirectory(top)) continue;
            try (var files = Files.walk(top)) {
                files.forEach(file -> {
                    String name = root.relativize(file).toString();
                    // Mixins are not real classes, and loading one throws an exception.
                    if (name.endsWith(".class") && !name.contains("mixin"))
                        names.add(name.substring(0, name.length() - 6)
                                .replace('/', '.')
                                .replace('\\', '.'));
                });
            } catch (IOException | UncheckedIOException ignored) {
                // Then they are loaded when they are needed.
            }
        }
        for (String name : names) {
            if (hasEnded) return;
            try {
                // Listing the constructors makes Java verify the class. The false means: do not initialise it.
                Class.forName(name, false, ClassPreloader.class.getClassLoader())
                        .getDeclaredConstructors();
                loaded++;
            } catch (Throwable other) {
                // Probably needs a mod that is not installed. If somebody uses the class, they will get the error.
                failed++;
            }
        }
    }

    public static String stats() {
        return "CLASSES read=" + loaded + " failed=" + failed + " ms=" + nanos / 1000000;
    }
}
