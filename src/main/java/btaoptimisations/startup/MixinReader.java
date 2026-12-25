package btaoptimisations.startup;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

/** Reads the annotations of a mixin from its class file, without loading the class. */
public final class MixinReader {
    private MixinReader() {}

    static final String MIXIN = "Lorg/spongepowered/asm/mixin/Mixin;";

    static ClassNode read(byte[] classFile) {
        var node = new ClassNode();
        new ClassReader(classFile).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return node;
    }

    /** The classes that a mixin applies to. Empty if this is not a mixin. */
    static Set<String> targets(ClassNode mixin) {
        var targets = new LinkedHashSet<String>();
        for (var annotation : join(mixin.visibleAnnotations, mixin.invisibleAnnotations)) {
            if (!annotation.desc.equals(MIXIN)) continue;
            for (Object type : listOf(annotation, "value")) targets.add(((Type) type).getInternalName());
            for (Object name : listOf(annotation, "targets")) {
                targets.add(name.toString().replace('.', '/'));
            }
        }
        return targets;
    }

    /** Everything that a mixin changes. Empty if this is not a mixin. */
    public static List<ModChange> changes(String mod, ClassNode mixin) {
        var result = new ArrayList<ModChange>();
        for (String owner : targets(mixin)) {
            for (var method : mixin.methods) {
                for (var annotation : annotations(method)) {
                    boolean isOverwrite = annotation.desc.endsWith("/Overwrite;");
                    boolean isRedirect = annotation.desc.endsWith("/Redirect;");
                    var calls = isRedirect ? callsAt(annotation) : Set.<String>of();
                    for (String name : isOverwrite ? List.of(method.name) : methodsOf(annotation)) {
                        result.add(new ModChange(mod, owner, name, isOverwrite || isRedirect, calls));
                    }
                }
            }
        }
        return result;
    }

    /** The calls that the injections of a mixin into this method are attached to. */
    static Set<String> callsNeeded(ClassNode mixin, String methodName) {
        var calls = new HashSet<String>();
        for (var method : mixin.methods) {
            for (var annotation : annotations(method)) {
                for (String name : methodsOf(annotation)) {
                    if (ModChange.isSame(name, methodName)) calls.addAll(callsAt(annotation));
                }
            }
        }
        return calls;
    }

    /** The names of the methods in an injection's {@code method = …}. */
    private static List<String> methodsOf(AnnotationNode injection) {
        var names = new ArrayList<String>();
        for (Object selector : listOf(injection, "method")) names.add(methodName(selector.toString()));
        return names;
    }

    /** The calls in an injection's {@code at = @At(target = …)}. */
    private static Set<String> callsAt(AnnotationNode injection) {
        var calls = new HashSet<String>();
        for (Object at : listOf(injection, "at")) {
            if (!(at instanceof AnnotationNode annotation)) continue;
            for (Object target : listOf(annotation, "target")) {
                calls.add(target.toString().replaceAll("\\s", ""));
            }
        }
        return calls;
    }

    /** Selectors look like {@code name}, {@code name(I)V} or {@code Lsome/Class;name(I)V}. */
    private static String methodName(String selector) {
        int ownerEnd = selector.startsWith("L") ? selector.indexOf(';') : -1;
        int parameters = selector.indexOf('(', ownerEnd + 1);
        String name = selector.substring(ownerEnd + 1, parameters < 0 ? selector.length() : parameters)
                .trim();
        // Mixin also takes patterns.
        return name.matches("[\\w$<>]+") ? name : ModChange.ANY;
    }

    private static List<AnnotationNode> annotations(MethodNode method) {
        return join(method.visibleAnnotations, method.invisibleAnnotations);
    }

    private static List<AnnotationNode> join(List<AnnotationNode> visible, List<AnnotationNode> invisible) {
        var all = new ArrayList<AnnotationNode>();
        if (visible != null) all.addAll(visible);
        if (invisible != null) all.addAll(invisible);
        return all;
    }

    /** An element of an annotation as a list, also if it is a single value or missing. */
    private static List<?> listOf(AnnotationNode annotation, String element) {
        if (annotation.values == null) return List.of();
        // The list has a name, its value, the next name, its value and so on.
        for (int i = 0; i < annotation.values.size(); i += 2) {
            if (!annotation.values.get(i).equals(element)) continue;
            Object value = annotation.values.get(i + 1);
            return value instanceof List<?> list ? list : List.of(value);
        }
        return List.of();
    }
}
