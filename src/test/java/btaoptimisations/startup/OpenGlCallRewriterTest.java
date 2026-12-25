package btaoptimisations.startup;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.objectweb.asm.Opcodes.*;

import java.lang.reflect.InvocationTargetException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

/** LWJGL's OpenGL classes as the game and other mods see them while Vulkan is in use. */
class OpenGlCallRewriterTest {
    @Test
    void everyFunctionGoesToVulkanOrSaysThatItCannot() throws Exception {
        int served = 0;
        for (String name : List.of("GL11", "GL11C", "GL14", "GL15C", "GL20", "GL30", "GL41", "GL46")) {
            var node = new ClassNode();
            try (var in = OpenGlCallRewriterTest.class.getResourceAsStream("/org/lwjgl/opengl/" + name + ".class")) {
                new ClassReader(in).accept(node, ClassReader.SKIP_FRAMES);
            }
            OpenGlCallRewriter.sendToVulkan(node);
            for (var method : node.methods) {
                if (!method.name.startsWith("gl")) continue;
                assertTrue((method.access & ACC_NATIVE) == 0);
                boolean goes = false;
                for (var instruction : method.instructions)
                    if (instruction instanceof MethodInsnNode m
                            && m.owner.equals("btaoptimisations/vulkan/OpenGlOnVulkan")) goes = true;
                assertTrue(goes == OpenGlCallRewriter.supports(method.name, method.desc));
                if (goes) served++;
            }
            // Load it for real. The original would look for a driver.
            var out = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS) {
                @Override
                protected String getCommonSuperClass(String a, String b) {
                    return "java/lang/Object";
                }
            };
            node.accept(out);
            var type = new ClassLoader(OpenGlCallRewriterTest.class.getClassLoader()) {
                Class<?> define(byte[] code) {
                    return defineClass(null, code, 0, code.length);
                }
            }.define(out.toByteArray());
            if (!name.equals("GL11C")) continue;
            Class.forName(type.getName(), true, type.getClassLoader());
            var lineWidth = type.getMethod("glLineWidth", float.class);
            var failure = assertThrows(InvocationTargetException.class, () -> lineWidth.invoke(null, 1f));
            assertTrue(failure.getCause() instanceof UnsupportedOperationException);
        }
        assertTrue(served > 100, "" + served);
    }

    @Test
    void supportsWhatOtherModsUse() {
        for (String need : List.of(
                "glLogicOp(I)V",
                "glBlendFuncSeparate(IIII)V",
                "glGetIntegerv(I[I)V",
                "glReadPixels(IIIIIILjava/nio/ByteBuffer;)V"))
            assertTrue(
                    OpenGlCallRewriter.supports(
                            need.substring(0, need.indexOf('(')), need.substring(need.indexOf('('))),
                    "" + need);
    }
}
