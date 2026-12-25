package btaoptimisations.startup;

import static org.objectweb.asm.Opcodes.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashSet;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Makes LWJGL's OpenGL classes call {@code OpenGlOnVulkan}, for the Vulkan renderer. BTA and other mods go on calling
 * OpenGL and do not notice. {@code glDrawArrays} calls {@code OpenGlOnVulkan.drawArrays}, and so on.
 *
 * <p>If there is no such method, the OpenGL function throws an exception. {@link ModCompatibility} looks for such calls in
 * other mods beforehand, and then chooses OpenGL.
 */
public final class OpenGlCallRewriter {
    private OpenGlCallRewriter() {}

    private static final String DEVICE = "btaoptimisations/vulkan/OpenGlOnVulkan";
    private static Set<String> supported;

    /** Whether there is a counterpart for this OpenGL function. */
    public static boolean supports(String function, String descriptor) {
        return function.length() > 2 && supported().contains(counterpart(function) + descriptor);
    }

    private static String counterpart(String function) {
        return Character.toLowerCase(function.charAt(2)) + function.substring(3);
    }

    /** Name and descriptor of all public static methods. Reads the class file, because it is too early to load the class. */
    private static synchronized Set<String> supported() {
        if (supported != null) return supported;
        var device = new ClassNode();
        try (var in = OpenGlCallRewriter.class.getResourceAsStream("/" + DEVICE + ".class")) {
            if (in == null) throw new IllegalStateException("The mod jar has no " + DEVICE);
            new ClassReader(in).accept(device, ClassReader.SKIP_CODE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        var found = new HashSet<String>();
        for (var method : device.methods)
            if ((method.access & ACC_PUBLIC) != 0 && (method.access & ACC_STATIC) != 0)
                found.add(method.name + method.desc);
        return supported = found;
    }

    /** Replaces the code of all functions in one of LWJGL's classes, such as GL11. */
    public static void sendToVulkan(ClassNode openGl) {
        for (var method : openGl.methods) {
            if (method.name.equals("<clinit>")) {
                // It would load the OpenGL library.
                clear(method);
                method.instructions.add(new InsnNode(RETURN));
            } else if ((method.access & ACC_STATIC) != 0 && method.name.startsWith("gl")) {
                method.access &= ~ACC_NATIVE;
                clear(method);
                if (supports(method.name, method.desc)) call(method);
                else refuse(method);
            }
        }
    }

    private static void clear(MethodNode method) {
        method.instructions = new InsnList();
        method.tryCatchBlocks.clear();
        method.localVariables = null;
        method.visibleLocalVariableAnnotations = method.invisibleLocalVariableAnnotations = null;
        method.maxLocals = method.maxStack = 0;
    }

    /** Writes {@code return OpenGlOnVulkan.name(argument1, argument2, …);} */
    private static void call(MethodNode method) {
        var code = method.instructions;
        int slot = 0;
        for (var argument : Type.getArgumentTypes(method.desc)) {
            code.add(new VarInsnNode(argument.getOpcode(ILOAD), slot));
            slot += argument.getSize();
        }
        code.add(new MethodInsnNode(INVOKESTATIC, DEVICE, counterpart(method.name), method.desc, false));
        code.add(new InsnNode(Type.getReturnType(method.desc).getOpcode(IRETURN)));
    }

    /** Writes {@code throw new UnsupportedOperationException(message);} */
    private static void refuse(MethodNode method) {
        String exception = "java/lang/UnsupportedOperationException";
        String message =
                method.name + method.desc + " is not available with the Vulkan renderer. Set renderer=opengl in"
                        + " config/btaoptimisations.properties.";
        var code = method.instructions;
        code.add(new TypeInsnNode(NEW, exception));
        code.add(new InsnNode(DUP));
        code.add(new LdcInsnNode(message));
        code.add(new MethodInsnNode(INVOKESPECIAL, exception, "<init>", "(Ljava/lang/String;)V", false));
        code.add(new InsnNode(ATHROW));
    }
}
