package dev.kxnar.bta;

import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Rewrite the client's draw commands where they are issued. The normal
 * client is never transformed. GLFW input, callbacks and polling stay intact. */
final class VulkanCalls {
    private static final String DEVICE="dev/kxnar/bta/vk/Commands";
    static void lower(ClassNode node) {
        int count=0;
        for (MethodNode method:node.methods) {
            var code=method.instructions;
            for (var op:code.toArray()) {
                if (op instanceof FieldInsnNode field && field.owner.equals("org/lwjgl/opengl/GLCapabilities")) {
                    code.insertBefore(op,new InsnNode(POP));
                    code.set(op,new InsnNode(ICONST_0));
                    continue;
                }
                if (!(op instanceof MethodInsnNode call)) continue;
                if (method.name.equals("removeEntry") && node.name.equals("net/minecraft/client/render/terrain/VertexBuffer")
                        && call.owner.equals("java/util/List") && call.name.equals("remove")) {
                    var after=new InsnList();
                    after.add(new InsnNode(DUP));
                    after.add(new VarInsnNode(ALOAD,0));
                    after.add(new FieldInsnNode(GETFIELD,node.name,"vbo","I"));
                    after.add(new VarInsnNode(ALOAD,1));
                    after.add(new MethodInsnNode(INVOKESTATIC,DEVICE,"removed",
                            "(ZILnet/minecraft/client/render/terrain/VertexBuffer$Entry;)V",false));
                    code.insert(op,after);
                }
                if (call.owner.equals("org/lwjgl/glfw/GLFW")) {
                    String target=switch(call.name) {
                        case "glfwCreateWindow" -> "createWindow";
                        case "glfwMakeContextCurrent" -> "start";
                        case "glfwSwapBuffers" -> "present";
                        case "glfwSwapInterval" -> "vsync";
                        case "glfwDestroyWindow" -> "close";
                        default -> null;
                    };
                    if (target!=null) { call.name=target; call.owner=DEVICE; }
                } else if (call.owner.equals("net/minecraft/client/render/OpenGLHelper") && call.name.equals("testCapabilities")) {
                    code.set(op,new InsnNode(POP));
                } else if (call.owner.equals("org/lwjgl/opengl/GL")) {
                    if (call.desc.startsWith("(Z")) code.insertBefore(op,new InsnNode(POP));
                    code.set(op,new InsnNode(ACONST_NULL));
                } else if (call.owner.equals("org/lwjgl/opengl/GLDebugMessageCallback")) {
                    if (call.name.equals("create")) code.insertBefore(op,new InsnNode(POP));
                    code.set(op,new InsnNode(call.name.equals("create") ? ACONST_NULL : POP));
                } else if (call.name.equals("glDebugMessageCallback")) {
                    code.insertBefore(op,new InsnNode(POP2));
                    code.set(op,new InsnNode(POP));
                } else if (call.owner.startsWith("org/lwjgl/opengl/") && call.name.startsWith("gl")) {
                    if (op.getOpcode()!=INVOKESTATIC) throw new IllegalStateException("Unexpected graphics call "+call.name);
                    call.owner=DEVICE;
                    call.name=Character.toLowerCase(call.name.charAt(2))+call.name.substring(3);
                    if (call.name.equals("bufferSubData") && method.name.equals("insertAtIndex")
                            && node.name.equals("net/minecraft/client/render/terrain/VertexBuffer")) {
                        code.insertBefore(op,new VarInsnNode(ALOAD,1));
                        code.insertBefore(op,new TypeInsnNode(INSTANCEOF,
                                "net/minecraft/client/render/tessellator/TessellatorTerrainImpl$TerrainVertexData"));
                        call.name="entry";
                        call.desc="(IJLjava/nio/ByteBuffer;Z)V";
                    }
                    count++;
                }
            }
        }
        if (Boolean.getBoolean("btaopt.audit")) System.out.println("VULKAN_SITES "+node.name+" calls="+count);
    }
}
