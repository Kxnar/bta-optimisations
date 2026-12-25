package btaoptimisations.startup;

import static org.junit.jupiter.api.Assertions.assertTrue;

import btaoptimisations.threads.PerThreadState;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

/** The classes of the game whose static fields every worker needs a copy of. */
class StaticFieldRewriterTest {
    private static ClassNode read(String name) throws IOException {
        try (InputStream in = StaticFieldRewriterTest.class.getResourceAsStream("/" + name + ".class")) {
            var node = new ClassNode();
            new ClassReader(in).accept(node, ClassReader.SKIP_FRAMES);
            return node;
        }
    }

    @Test
    void everyReplacementExistsAndIsUsed() throws Exception {
        Set<String> replacements = new HashSet<>(), used = new TreeSet<>();
        for (var method : PerThreadState.class.getDeclaredMethods())
            replacements.add(method.getName() + Type.getMethodDescriptor(method));
        for (String part : List.of("World", "Meshes"))
            for (String target :
                    MixinReader.targets(read("btaoptimisations/mixin/worldgen/StaticFieldsMixin$" + part))) {
                ClassNode node = read(target);
                assertTrue(StaticFieldRewriter.rewrite(node) > 0, target + " has nothing to replace");
                for (var method : node.methods)
                    for (var instruction : method.instructions)
                        if (instruction instanceof MethodInsnNode call && call.owner.endsWith("/PerThreadState"))
                            used.add(call.name + call.desc);
            }
        for (String call : used) assertTrue(replacements.contains(call), call + " is missing");
        for (String method : replacements)
            assertTrue(used.contains(method) || method.startsWith("meshScratch"), method + " is never used");
    }
}
