package btaoptimisations.startup;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

/**
 * Looks through the classes of other mods for what could clash with ours: the methods their mixins change, direct use
 * of chunk storage, and OpenGL calls. {@link PatchSelector} then leaves out what would not work.
 */
public final class ModCompatibility {
    /** Versions that were played together with this mod. All others are examined at every start. */
    private static final Map<String, String> TESTED =
            Map.of("halplibe", "6.2.0+8.0.1", "modmenu", "5.0.2", "legacyui", "2.1.0-8.0.1", "btabench", "1.0.0");

    private static final Set<String> NOT_A_MOD =
            Set.of("minecraft", "java", "fabricloader", "mixinextras", "btaoptimisations");

    private static final String OPENGL = "org/lwjgl/opengl/";
    private static final String CHUNK_SECTION = "net/minecraft/core/world/chunk/ChunkSection";
    /** The arrays of a section, which our storage replaces or shares. */
    private static final Set<String> SECTION_FIELDS = Set.of("blocks", "data", "lightData", "biome");

    /** A class file without any of these is not worth parsing. That saves most of the time for a large mod. */
    private static final List<byte[]> INTERESTING =
            List.of(ascii(MixinReader.MIXIN), ascii(OPENGL), ascii(CHUNK_SECTION));

    public final List<ModChange> changes = new ArrayList<>();
    /** Mods that read or write the arrays of chunk sections themselves. */
    final Set<String> modsUsingChunkStorage = new TreeSet<>();
    /** OpenGL functions that the Vulkan renderer lacks, each with a mod that calls it. */
    final Map<String, String> missingOpenGl = new TreeMap<>();

    int modsExamined;

    static ModCompatibility scan() {
        var result = new ModCompatibility();
        for (var mod : FabricLoader.getInstance().getAllMods()) {
            var about = mod.getMetadata();
            String id = about.getId();
            boolean isTested = about.getVersion().getFriendlyString().equals(TESTED.get(id));
            // Loom makes a mod of each library that a mod brings along.
            boolean isLibrary = about.containsCustomValue("fabric-loom:generated");
            if (NOT_A_MOD.contains(id) || isTested || isLibrary) continue;
            result.modsExamined++;
            try {
                for (Path root : mod.getRootPaths()) result.examineFiles(id, root);
            } catch (IOException | RuntimeException e) {
                PatchSelector.log("Cannot examine " + id + ", so it counts as changing everything: " + e);
                result.changes.add(ModChange.everything(id));
            }
        }
        return result;
    }

    private void examineFiles(String mod, Path root) throws IOException {
        List<Path> classFiles;
        try (var files = Files.walk(root)) {
            classFiles = files.filter(file -> file.toString().endsWith(".class"))
                    .filter(Files::isRegularFile)
                    .toList();
        }
        for (Path file : classFiles) {
            byte[] content = Files.readAllBytes(file);
            if (INTERESTING.stream().anyMatch(name -> contains(content, name))) {
                examine(mod, MixinReader.read(content));
            }
        }
    }

    private void examine(String mod, ClassNode node) {
        changes.addAll(MixinReader.changes(mod, node));
        for (var method : node.methods) {
            for (var instruction : method.instructions) {
                if (usesChunkStorage(instruction)) modsUsingChunkStorage.add(mod);
                if (instruction instanceof MethodInsnNode call && isMissingOpenGl(call)) {
                    missingOpenGl.putIfAbsent(call.name, mod);
                }
            }
        }
    }

    private static boolean usesChunkStorage(AbstractInsnNode instruction) {
        return instruction instanceof FieldInsnNode field
                && field.owner.equals(CHUNK_SECTION)
                && SECTION_FIELDS.contains(field.name);
    }

    private static boolean isMissingOpenGl(MethodInsnNode call) {
        if (!call.owner.startsWith(OPENGL)) return false;
        // GL11 or GL30C, for example. The others are extensions.
        boolean isCore = call.owner.substring(OPENGL.length()).matches("GL\\d\\dC?");
        return !isCore || !OpenGlCallRewriter.supports(call.name, call.desc);
    }

    /** The first mod that changes one of these methods, or any if none are given, in classes with this prefix, or null. */
    public String touches(String classPrefix, String... methods) {
        for (var change : changes) {
            boolean isInClass =
                    change.owner().equals(ModChange.ANY) || change.owner().startsWith(classPrefix);
            if (!isInClass) continue;
            if (methods.length == 0) return change.mod();
            for (String method : methods) {
                if (ModChange.isSame(change.method(), method)) return change.mod();
            }
        }
        return null;
    }

    /** A mod whose change takes away an instruction or method that this mixin of ours needs, or null. */
    public String clash(ClassNode ourMixin) {
        if (changes.isEmpty()) return null;
        for (var ours : MixinReader.changes("", ourMixin)) {
            for (var theirs : changes) {
                if (!theirs.replaces() || !ours.isSameMethod(theirs)) continue;
                if (theirs.isOverwrite() || ours.isOverwrite()) return theirs.mod();
                var needed = MixinReader.callsNeeded(ourMixin, ours.method());
                if (!Collections.disjoint(needed, theirs.calls())) return theirs.mod();
            }
        }
        return null;
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    public static boolean contains(byte[] bytes, byte[] part) {
        for (int start = 0; start <= bytes.length - part.length; start++) {
            if (bytes[start] != part[0]) continue;
            int length = 1;
            while (length < part.length && bytes[start + length] == part[length]) length++;
            if (length == part.length) return true;
        }
        return false;
    }
}
