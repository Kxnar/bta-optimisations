package dev.kxnar.bta.startup;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

/**
 * Looks through the classes of other mods for what could clash with ours: the
 * methods their mixins change, direct use of chunk storage, and OpenGL calls.
 */
public final class ModCompatibility {
    /** Played with this mod. Anything else is examined at every start. */
    private static final Map<String, String> TESTED = Map.of(
            "halplibe",
            "6.2.0+8.0.1",
            "modmenu",
            "5.0.2",
            "legacyui",
            "2.1.0-8.0.1",
            "optfixture",
            "1.0.0",
            "btabench",
            "1.0.0",
            "bta_timing",
            "0.2.0");

    private static final Set<String> OURS =
            Set.of("minecraft", "java", "fabricloader", "mixinextras", "btaoptimisations");
    private static final byte[][] WANTED = {
        "Lorg/spongepowered/asm/mixin/Mixin;".getBytes(StandardCharsets.US_ASCII),
        "org/lwjgl/opengl/".getBytes(StandardCharsets.US_ASCII),
        "net/minecraft/core/world/chunk/ChunkSection".getBytes(StandardCharsets.US_ASCII)
    };

    /** One change by another mod. The method is "*" if it cannot be told, and calls are the targets of a redirect. */
    public record Change(String mod, String owner, String method, boolean replaces, Set<String> calls) {}

    public final List<Change> changes = new ArrayList<>();
    /** Mods that read or write section arrays themselves. */
    final Set<String> storage = new TreeSet<>();
    /** OpenGL functions that the Vulkan renderer lacks, with the mod that wants them. */
    final Map<String, String> missing = new TreeMap<>();

    int examined;

    static ModCompatibility scan() {
        var result = new ModCompatibility();
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            var info = mod.getMetadata();
            String id = info.getId(), version = info.getVersion().getFriendlyString();
            if (OURS.contains(id)
                    || version.equals(TESTED.get(id))
                    || info.containsCustomValue("fabric-loom:generated")) continue;
            result.examined++;
            try {
                for (Path root : mod.getRootPaths()) result.walk(id, root);
            } catch (IOException | RuntimeException e) {
                PatchSelector.log("Cannot examine " + id + ", so it counts as changing everything: " + e);
                result.changes.add(new Change(id, "*", "*", true, Set.of()));
            }
        }
        return result;
    }

    private void walk(String mod, Path root) throws IOException {
        try (var files = Files.walk(root)) {
            for (var it = files.iterator(); it.hasNext(); ) {
                Path file = it.next();
                if (!file.toString().endsWith(".class") || !Files.isRegularFile(file)) continue;
                byte[] code = Files.readAllBytes(file);
                for (byte[] name : WANTED)
                    if (contains(code, name)) {
                        examine(mod, code);
                        break;
                    }
            }
        }
    }

    public static boolean contains(byte[] in, byte[] what) {
        outer:
        for (int i = 0, n = in.length - what.length; i <= n; i++) {
            if (in[i] != what[0]) continue;
            for (int j = 1; j < what.length; j++) if (in[i + j] != what[j]) continue outer;
            return true;
        }
        return false;
    }

    private void examine(String mod, byte[] code) {
        var node = read(code);
        for (var change : changes(mod, node)) changes.add(change);
        for (var method : node.methods)
            for (var instruction : method.instructions) {
                if (instruction instanceof FieldInsnNode field
                        && field.owner.equals("net/minecraft/core/world/chunk/ChunkSection")
                        && Set.of("blocks", "data", "lightData", "biome").contains(field.name)) storage.add(mod);
                if (instruction instanceof MethodInsnNode call
                        && call.owner.startsWith("org/lwjgl/opengl/")
                        && !(call.owner.matches("org/lwjgl/opengl/GL\\d\\dC?")
                                && OpenGlCallRewriter.supports(call.name, call.desc)))
                    missing.putIfAbsent(call.name, mod);
            }
    }

    static ClassNode read(byte[] code) {
        var node = new ClassNode();
        new ClassReader(code).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return node;
    }

    private static List<AnnotationNode> notes(List<AnnotationNode> visible, List<AnnotationNode> hidden) {
        var all = new ArrayList<AnnotationNode>();
        if (visible != null) all.addAll(visible);
        if (hidden != null) all.addAll(hidden);
        return all;
    }

    private static Object value(AnnotationNode note, String key) {
        if (note.values != null)
            for (int i = 0; i < note.values.size(); i += 2)
                if (note.values.get(i).equals(key)) return note.values.get(i + 1);
        return null;
    }

    private static List<?> list(Object value) {
        return value == null ? List.of() : value instanceof List<?> l ? l : List.of(value);
    }

    /** The classes that a mixin applies to. Empty if this is not a mixin. */
    static Set<String> targets(ClassNode node) {
        var owners = new LinkedHashSet<String>();
        for (var note : notes(node.visibleAnnotations, node.invisibleAnnotations)) {
            if (!note.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;")) continue;
            for (Object object : list(value(note, "value"))) owners.add(((Type) object).getInternalName());
            for (Object object : list(value(note, "targets")))
                owners.add(object.toString().replace('.', '/'));
        }
        return owners;
    }

    public static List<Change> changes(String mod, ClassNode node) {
        var owners = targets(node);
        if (owners.isEmpty()) return List.of();
        var result = new ArrayList<Change>();
        for (var method : node.methods)
            for (var note : notes(method.visibleAnnotations, method.invisibleAnnotations)) {
                String kind = note.desc.substring(note.desc.lastIndexOf('/') + 1);
                Collection<String> names;
                if (kind.equals("Overwrite;")) names = List.of(method.name);
                else {
                    names = new ArrayList<>();
                    for (Object object : list(value(note, "method"))) names.add(name(object.toString()));
                    if (names.isEmpty()) continue;
                }
                boolean redirect = kind.equals("Redirect;");
                var calls = new HashSet<String>();
                for (Object at : list(value(note, "at")))
                    if (at instanceof AnnotationNode annotation && value(annotation, "target") != null)
                        calls.add(value(annotation, "target").toString().replaceAll("\\s", ""));
                for (String owner : owners)
                    for (String name : names)
                        result.add(new Change(
                                mod, owner, name, redirect || kind.equals("Overwrite;"), redirect ? calls : Set.of()));
            }
        return result;
    }

    private static String name(String selector) {
        int from = selector.startsWith("L") && selector.indexOf(';') > 0 ? selector.indexOf(';') + 1 : 0;
        int to = selector.indexOf('(', from);
        String name = (to < 0 ? selector.substring(from) : selector.substring(from, to)).trim();
        return name.isEmpty() || !name.matches("[\\w$<>]+") ? "*" : name;
    }

    private static boolean same(String a, String b) {
        return a.equals("*") || b.equals("*") || a.equals(b);
    }

    /** The first mod that changes a class with this prefix, or null. */
    public String touches(String prefix, String... methods) {
        for (var c : changes) {
            if (!c.owner.equals("*") && !c.owner.startsWith(prefix)) continue;
            if (methods.length == 0) return c.mod;
            for (String m : methods) if (same(c.method, m)) return c.mod;
        }
        return null;
    }

    /** A mod whose change takes away an instruction or method that this mixin of ours needs, or null. */
    public String clash(ClassNode mixin) {
        if (changes.isEmpty()) return null;
        for (var mine : changes("", mixin))
            for (var theirs : changes) {
                if (!theirs.replaces || !same(mine.owner, theirs.owner) || !same(mine.method, theirs.method)) continue;
                if (theirs.calls.isEmpty() || mine.replaces && mine.calls.isEmpty()) return theirs.mod;
                if (!Collections.disjoint(targetsOf(mixin, mine.method), theirs.calls)) return theirs.mod;
            }
        return null;
    }

    private static Set<String> targetsOf(ClassNode mixin, String name) {
        var all = new HashSet<String>();
        for (var method : mixin.methods)
            for (var note : notes(method.visibleAnnotations, method.invisibleAnnotations)) {
                boolean here = false;
                for (Object object : list(value(note, "method"))) here |= same(name(object.toString()), name);
                if (here)
                    for (Object at : list(value(note, "at")))
                        if (at instanceof AnnotationNode annotation && value(annotation, "target") != null)
                            all.add(value(annotation, "target").toString().replaceAll("\\s", ""));
            }
        return all;
    }
}
