package dev.kxnar.bta.startup;

import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

/**
 * Every OpenGL call in the game must have a Vulkan version, also those of screens that no other test opens.
 * This only reads class files, so it needs no graphics card.
 */
class VulkanCoverageTest {
    private static final String DEVICE = "dev/kxnar/bta/vulkan/OpenGlOnVulkan";
    private static final String OPENGL = "org/lwjgl/opengl/";
    private static final Set<String> CONTEXT = Set.of(
            "glfwCreateWindow",
            "glfwMakeContextCurrent",
            "glfwSwapBuffers",
            "glfwSwapInterval",
            "glfwDestroyWindow",
            "glfwGetProcAddress",
            "glfwExtensionSupported");

    private static ClassNode read(InputStream input) throws IOException {
        try (input) {
            ClassNode node = new ClassNode();
            new ClassReader(input).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return node;
        }
    }

    private static boolean graphics(MethodInsnNode call) {
        return (call.owner.startsWith(OPENGL)
                        && !call.owner.equals(OPENGL + "Display")
                        && !call.owner.equals(OPENGL + "EventQueue")
                        && !call.owner.equals(OPENGL + "DisplayMode"))
                || call.owner.equals("org/lwjgl/glfw/GLFW") && CONTEXT.contains(call.name);
    }

    @Test
    void theWholeGameCanRunWithVulkan() throws Exception {
        var loader = VulkanCoverageTest.class.getClassLoader();
        InputStream implementation = loader.getResourceAsStream(DEVICE + ".class");
        if (implementation == null) fail("The mod jar has no " + DEVICE);
        Set<String> signatures = new HashSet<>(), targets = new HashSet<>();
        for (var m : read(implementation).methods) signatures.add(m.name + m.desc);
        var mixin = read(loader.getResourceAsStream("dev/kxnar/bta/mixin/vulkan/ClientOpenGlMixin.class"));
        for (var annotation : mixin.invisibleAnnotations) {
            if (!annotation.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;")) continue;
            for (int i = 0; i < annotation.values.size(); i += 2)
                if (annotation.values.get(i).equals("targets"))
                    for (Object key : (List<?>) annotation.values.get(i + 1))
                        targets.add(key.toString().replace('.', '/'));
        }
        // The client archive cannot expose GL calls introduced by our texture helpers.
        for (String helper :
                List.of("texture/MenuBackgroundPixels", "texture/MipmapGenerator", "texture/TextureUploads")) {
            ClassNode type = read(loader.getResourceAsStream("dev/kxnar/bta/" + helper + ".class"));
            if (!targets.contains(type.name)) fail("Missing Vulkan target " + type.name);
            OpenGlCallRewriter.lower(type);
            for (var method : type.methods)
                for (var instruction : method.instructions)
                    if (instruction instanceof MethodInsnNode call
                            && (graphics(call)
                                    || call.owner.equals(DEVICE) && !signatures.contains(call.name + call.desc)))
                        fail(type.name + " " + call.name + call.desc);
        }
        var url = loader.getResource("net/minecraft/client/Minecraft.class");
        var connection = (JarURLConnection) Objects.requireNonNull(url).openConnection();
        connection.setUseCaches(false);
        int classes = 0, calls = 0;
        Set<String> missing = new TreeSet<>();
        try (var client = connection.getJarFile()) {
            for (var e : Collections.list(client.entries())) {
                String path = e.getName();
                if (!path.endsWith(".class")
                        || !(path.startsWith("net/")
                                || path.startsWith("org/useless/")
                                || path.startsWith("com/github/zarzelcow/"))) continue;
                // Separate offline executable with its own GLFW loop, never a game screen.
                if (path.equals("net/betterthanadventure/utils/ColorizerGenerator.class")) continue;
                ClassNode type = read(client.getInputStream(e));
                boolean graphics = false;
                for (var method : type.methods)
                    for (var instruction : method.instructions)
                        if (instruction instanceof MethodInsnNode call && graphics(call)) graphics = true;
                if (!graphics) continue;
                classes++;
                if (!targets.contains(type.name)) missing.add("target " + type.name);
                OpenGlCallRewriter.lower(type);
                for (var method : type.methods)
                    for (var instruction : method.instructions) {
                        if (instruction instanceof MethodInsnNode call) {
                            if (graphics(call)) missing.add(type.name + " " + call.owner + "." + call.name);
                            if (call.owner.equals(DEVICE)) {
                                calls++;
                                if (!signatures.contains(call.name + call.desc))
                                    missing.add(type.name + " " + call.name + call.desc);
                            }
                        }
                        if (instruction instanceof FieldInsnNode f && f.owner.equals(OPENGL + "GLCapabilities"))
                            missing.add(type.name + " " + f.name);
                    }
            }
        }
        if (!missing.isEmpty() || classes < 50 || calls < 100)
            fail("Vulkan sites " + classes + "/" + calls + " " + missing);
    }
}
