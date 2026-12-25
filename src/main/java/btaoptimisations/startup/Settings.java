package btaoptimisations.startup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Reads config/btaoptimisations.properties. A line "name=value" does the same as -Dbtaopt.name=value, but if both are there,
 * the command line wins.
 */
final class Settings {
    private Settings() {}

    private static final String DEFAULT = """
        # BTA Optimisations. Delete this file to get the defaults back.
        #
        # renderer: auto, vulkan or opengl.
        #   auto uses Vulkan if the graphics driver and the other mods allow it.
        # world: auto, on or off.
        #   Loads, generates, decorates and lights chunks on all cores. auto turns it off
        #   if another mod changes world generation or chunk storage.
        # meshes: auto, on or off.
        #   Builds chunk meshes on all cores. auto turns it off if another mod changes
        #   terrain rendering.
        renderer=auto
        world=auto
        meshes=auto
        """;

    static void load() {
        Path file = FabricLoader.getInstance().getConfigDir().resolve("btaoptimisations.properties");
        try {
            if (!Files.exists(file)) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, DEFAULT);
            }
            var values = new Properties();
            try (var in = Files.newBufferedReader(file)) {
                values.load(in);
            }
            for (String name : values.stringPropertyNames()) {
                String key = "btaopt." + name;
                if (System.getProperty(key) == null)
                    System.setProperty(key, values.getProperty(name).trim());
            }
        } catch (IOException | IllegalArgumentException e) {
            PatchSelector.log("Cannot read " + file + ", using the defaults: " + e);
        }
    }

    static String get(String name) {
        return System.getProperty("btaopt." + name, "auto");
    }
}
