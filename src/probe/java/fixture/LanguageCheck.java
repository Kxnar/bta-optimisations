package fixture;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.options.components.LanguagePackListComponent;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.texture.stitcher.TextureRegistry;
import net.minecraft.core.lang.I18n;
import net.minecraft.core.lang.LanguageSeeker;

final class LanguageCheck {
    private static String info(String id) {
        return "{\"id\":\"" + id + "\",\"name\":\"Fixture\",\"region\":\"Test\",\"credits\":[\"Test\"]}";
    }

    private static void archive(Path file, String id, String value) throws Exception {
        try (var zip = new ZipOutputStream(Files.newOutputStream(file, StandardOpenOption.CREATE_NEW))) {
            zip.putNextEntry(new ZipEntry("lang_info.json"));
            zip.write(info(id).getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("fixture.lang"));
            zip.write(("fixture.label=" + value + "\n").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
    }

    private static void choose(Minecraft minecraft, Checks checks, String expected) throws Exception {
        var component = new LanguagePackListComponent();
        component.init(minecraft);
        if (component.getHeight() != 64) throw new AssertionError("unexpected languages");
        component.onMouseClick(0, 0, 0, 225, 8, 42);
        var lang = I18n.getInstance().getCurrentLanguage();
        String label = I18n.getInstance().translateKey("fixture.label");
        if (!"zz_FX".equals(lang.getId()) || !expected.equals(label)) throw new AssertionError("stale language");
        checks.data.writeUTF(label);
        component.onMouseClick(0, 0, 0, 225, 8, 9);
        if (!I18n.getInstance().getCurrentLanguage().isDefault()) throw new AssertionError("language restore");
    }

    static void verify(Minecraft minecraft) throws Exception {
        Path root = LanguageSeeker.LANGUAGE_DIR.toPath().toAbsolutePath().normalize();
        if (!Path.of("").toRealPath().resolve("languages").equals(root)
                || Files.isSymbolicLink(root)
                || !"en_US".equals(GameSettings.LANGUAGE.value)) throw new AssertionError("unexpected languages root");
        Files.createDirectories(root);
        try (var files = Files.list(root)) {
            if (files.findAny().isPresent()) throw new AssertionError("existing languages");
        }
        int generation = TextureRegistry.reloadGeneration;
        var checks = new Checks();
        Path folder = Files.createDirectory(root.resolve("local"));
        Files.writeString(folder.resolve("lang_info.json"), info("zz_FX"));
        Files.writeString(folder.resolve("fixture.lang"), "fixture.label=First\n");
        choose(minecraft, checks, "First");
        Files.writeString(folder.resolve("fixture.lang"), "fixture.label=Other\n");
        choose(minecraft, checks, "Other");
        Files.move(folder, root.getParent().resolve("language-out"));
        archive(root.resolve("one.zip"), "zz_FX", "Third");
        choose(minecraft, checks, "Third");
        for (int i = 0; i < 12; i++) archive(root.resolve("extra" + i + ".zip"), "none" + i, "Empty");
        if (LanguageSeeker.seek("zz_missing") != null) throw new AssertionError("unexpected language");
        if (generation != TextureRegistry.reloadGeneration) throw new AssertionError("language triggered atlas reload");
        int count = 0;
        try (var fds = Files.list(Path.of("/proc/self/fd"))) {
            for (Path fd : fds.toList()) {
                try {
                    if (Files.readSymbolicLink(fd).startsWith(root)) count++;
                } catch (NoSuchFileException ignored) {
                }
            }
        }
        if (FabricLoader.getInstance().isModLoaded("btaoptimisations") && count != 0)
            throw new AssertionError("unclosed language zips " + count);
        System.out.println("FIXTURE language files open=" + count + " atlasReloads=0");
        checks.report("languages-3");
    }
}
