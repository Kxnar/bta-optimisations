package btaoptimisations.startup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.JarURLConnection;
import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

/**
 * Every OpenGL call in the game must have a Vulkan version, also those of screens that no other test opens.
 * This only reads class files, so it needs no graphics card.
 */
class VulkanCoverageTest {
    /** Has a context of its own, which VulkanWindowMixin replaces. */
    private static final String WINDOW = "net/minecraft/client/render/window/GameWindowGLFW";

    /** A separate program, never a screen of the game. */
    private static final String GENERATOR = "net/betterthanadventure/utils/ColorizerGenerator";

    /** Read key presses and the like. */
    private static final Set<String> NOT_GRAPHICS =
            Set.of("org/lwjgl/opengl/Display", "org/lwjgl/opengl/EventQueue", "org/lwjgl/opengl/DisplayMode");

    /** The classes that are rewritten, and one that only calls them. */
    private static final String REACHES_VULKAN = "org/lwjgl/opengl/(GL\\d\\dC?|ARBFramebufferObject)";

    @Test
    void theWholeGameCanRunWithVulkan() throws IOException {
        var minecraft = getClass().getClassLoader().getResource("net/minecraft/client/Minecraft.class");
        var connection = (JarURLConnection) Objects.requireNonNull(minecraft).openConnection();
        connection.setUseCaches(false);
        int calls = 0;
        var missing = new TreeSet<String>();
        try (var client = connection.getJarFile()) {
            for (var entry : Collections.list(client.entries())) {
                if (!entry.getName().matches("(net|org/useless|com/github/zarzelcow)/.*\\.class")) continue;
                var type = new ClassNode();
                try (var in = client.getInputStream(entry)) {
                    new ClassReader(in).accept(type, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                }
                if (type.name.equals(WINDOW) || type.name.equals(GENERATOR)) continue;
                for (var method : type.methods)
                    for (var instruction : method.instructions) {
                        if (!(instruction instanceof MethodInsnNode call)
                                || !call.owner.startsWith("org/lwjgl/opengl/")
                                || NOT_GRAPHICS.contains(call.owner)) continue;
                        calls++;
                        if (!call.owner.matches(REACHES_VULKAN) || !OpenGlCallRewriter.supports(call.name, call.desc))
                            missing.add(type.name + " calls " + call.owner + "." + call.name + call.desc);
                    }
            }
        }
        assertEquals(Set.of(), missing);
        assertTrue(calls > 100, "only found " + calls + " calls");
    }
}
