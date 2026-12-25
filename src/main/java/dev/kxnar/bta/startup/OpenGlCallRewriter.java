package dev.kxnar.bta.startup;

import static org.objectweb.asm.Opcodes.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashSet;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/** Rewrite the client's draw commands where they are issued. The normal
 * client is never transformed. GLFW input, callbacks and polling stay intact. */
public final class OpenGlCallRewriter {
    private static final String DEVICE = "dev/kxnar/bta/vulkan/OpenGlOnVulkan";
    private static Set<String> known;

    /** Name and descriptor of everything that OpenGlOnVulkan implements. */
    public static synchronized Set<String> known() {
        if (known != null) return known;
        var set = new HashSet<String>();
        try (var in = OpenGlCallRewriter.class.getResourceAsStream("/" + DEVICE + ".class")) {
            if (in == null) throw new IllegalStateException("The mod jar has no " + DEVICE);
            new ClassReader(in)
                    .accept(
                            new ClassVisitor(ASM9) {
                                @Override
                                public MethodVisitor visitMethod(
                                        int access, String name, String desc, String sign, String[] thrown) {
                                    if ((access & ACC_PUBLIC) != 0 && (access & ACC_STATIC) != 0) set.add(name + desc);
                                    return null;
                                }
                            },
                            ClassReader.SKIP_CODE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return known = set;
    }

    private static String name(String gl) {
        return Character.toLowerCase(gl.charAt(2)) + gl.substring(3);
    }

    /** Whether a mod may call this OpenGL function while Vulkan is running. */
    public static boolean supports(String gl, String desc) {
        return gl.length() > 2 && known().contains(name(gl) + desc);
    }

    /**
     * Turns one of LWJGL's OpenGL classes into calls to OpenGlOnVulkan. The game's own
     * call sites are rewritten below. This is for other mods and for reflection.
     */
    public static void bridge(ClassNode node) {
        int served = 0;
        for (MethodNode method : node.methods) {
            if (method.name.equals("<clinit>")) {
                // It would load the OpenGL library.
                empty(method);
                method.instructions.add(new InsnNode(RETURN));
                continue;
            }
            if ((method.access & ACC_STATIC) == 0 || !method.name.startsWith("gl")) continue;
            method.access &= ~ACC_NATIVE;
            empty(method);
            var code = method.instructions;
            if (!supports(method.name, method.desc)) {
                code.add(new TypeInsnNode(NEW, "java/lang/UnsupportedOperationException"));
                code.add(new InsnNode(DUP));
                code.add(new LdcInsnNode(method.name + method.desc
                        + " is not available with the Vulkan renderer. Set renderer=opengl in"
                        + " config/btaoptimisations.properties."));
                code.add(new MethodInsnNode(
                        INVOKESPECIAL,
                        "java/lang/UnsupportedOperationException",
                        "<init>",
                        "(Ljava/lang/String;)V",
                        false));
                code.add(new InsnNode(ATHROW));
                continue;
            }
            int slot = 0;
            for (var type : Type.getArgumentTypes(method.desc)) {
                code.add(new VarInsnNode(type.getOpcode(ILOAD), slot));
                slot += type.getSize();
            }
            code.add(new MethodInsnNode(INVOKESTATIC, DEVICE, name(method.name), method.desc, false));
            code.add(new InsnNode(Type.getReturnType(method.desc).getOpcode(IRETURN)));
            served++;
        }
        if (Boolean.getBoolean("btaopt.audit")) System.out.println("VULKAN_BRIDGE " + node.name + " calls=" + served);
    }

    private static void empty(MethodNode method) {
        method.instructions = new InsnList();
        method.tryCatchBlocks.clear();
        method.localVariables = null;
        method.visibleLocalVariableAnnotations = method.invisibleLocalVariableAnnotations = null;
        method.maxLocals = method.maxStack = 0;
    }

    public static void lower(ClassNode node) {
        int count = 0;
        for (MethodNode method : node.methods) {
            var code = method.instructions;
            for (var instruction : code.toArray()) {
                if (instruction instanceof FieldInsnNode field
                        && field.owner.equals("org/lwjgl/opengl/GLCapabilities")) {
                    code.insertBefore(instruction, new InsnNode(POP));
                    code.set(instruction, new InsnNode(ICONST_0));
                    continue;
                }
                if (!(instruction instanceof MethodInsnNode call)) continue;
                if (call.owner.equals("org/lwjgl/glfw/GLFW")) {
                    String target = switch (call.name) {
                        case "glfwCreateWindow" -> "createWindow";
                        case "glfwMakeContextCurrent" -> "start";
                        case "glfwSwapBuffers" -> "present";
                        case "glfwSwapInterval" -> "vsync";
                        case "glfwDestroyWindow" -> "close";
                        default -> null;
                    };
                    if (target != null) {
                        call.name = target;
                        call.owner = DEVICE;
                    }
                } else if (call.owner.equals("net/minecraft/client/render/OpenGLHelper")
                        && call.name.equals("testCapabilities")) {
                    code.set(instruction, new InsnNode(POP));
                } else if (call.owner.equals("org/lwjgl/opengl/GL")) {
                    if (call.desc.startsWith("(Z")) code.insertBefore(instruction, new InsnNode(POP));
                    code.set(instruction, new InsnNode(ACONST_NULL));
                } else if (call.owner.equals("org/lwjgl/opengl/GLDebugMessageCallback")) {
                    if (call.name.equals("create")) code.insertBefore(instruction, new InsnNode(POP));
                    code.set(instruction, new InsnNode(call.name.equals("create") ? ACONST_NULL : POP));
                } else if (call.name.equals("glDebugMessageCallback")) {
                    code.insertBefore(instruction, new InsnNode(POP2));
                    code.set(instruction, new InsnNode(POP));
                } else if (call.owner.startsWith("org/lwjgl/opengl/") && call.name.startsWith("gl")) {
                    if (instruction.getOpcode() != INVOKESTATIC)
                        throw new IllegalStateException("Unexpected graphics call " + call.name);
                    call.owner = DEVICE;
                    call.name = name(call.name);
                    count++;
                }
            }
        }
        if (Boolean.getBoolean("btaopt.audit")) System.out.println("VULKAN_SITES " + node.name + " calls=" + count);
    }
}
