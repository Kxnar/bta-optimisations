package dev.kxnar.bta;

import static org.objectweb.asm.Opcodes.*;

import dev.kxnar.bta.startup.ModCompatibility;
import dev.kxnar.bta.startup.OpenGlCallRewriter;
import java.lang.reflect.InvocationTargetException;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

/** What the startup check makes of another mod's classes, and the OpenGL classes that mods call. */
final class CompatTests {
    private static final String INJECTION = "Lorg/spongepowered/asm/mixin/injection/";

    private static ClassNode mixin(String target) {
        var node = new ClassNode();
        node.visit(V17, ACC_ABSTRACT, "other/Mixin", null, "java/lang/Object", null);
        node.visitAnnotation("Lorg/spongepowered/asm/mixin/Mixin;", false)
                .visitArray("targets")
                .visit(null, target);
        return node;
    }

    private static ClassNode change(ClassNode node, String kind, String method, String call) {
        var note = node.visitMethod(ACC_PRIVATE, "change" + node.methods.size(), "()V", null, null)
                .visitAnnotation(INJECTION + kind + ";", true);
        note.visitArray("method").visit(null, method);
        var at = note.visitAnnotation("at", INJECTION + "At;");
        at.visit("value", call == null ? "HEAD" : "INVOKE");
        if (call != null) at.visit("target", call);
        return node;
    }

    static void run() throws Exception {
        String world = "net.minecraft.core.world.World", call = "Lnet/minecraft/A;b()V";
        var mods = new ModCompatibility();
        mods.changes.addAll(ModCompatibility.changes("a", change(mixin(world), "Inject", "tick()V", null)));
        mods.changes.addAll(ModCompatibility.changes(
                "b", change(mixin(world), "Redirect", "Lnet/minecraft/core/world/World;save(Z)V", call)));
        assert mods.changes.size() == 2;
        assert mods.changes.get(0).owner().equals("net/minecraft/core/world/World")
                && mods.changes.get(0).method().equals("tick");
        assert mods.changes.get(1).method().equals("save")
                && mods.changes.get(1).calls().equals(Set.of(call));
        assert "a".equals(mods.touches("net/minecraft/core/world/World", "tick"))
                && mods.touches("net/minecraft/core/world/World", "load") == null;
        // Injections live side by side. Only a lost instruction or method breaks one of ours.
        assert mods.clash(change(mixin(world), "Inject", "tick", null)) == null;
        assert mods.clash(change(mixin(world), "Inject", "save", null)) == null;
        assert "b".equals(mods.clash(change(mixin(world), "Inject", "save", call)));
        assert "b".equals(mods.clash(change(mixin(world), "Redirect", "save", call)));
        assert mods.clash(change(mixin(world), "Redirect", "save", "Lnet/minecraft/A;c()V")) == null;
        assert mods.clash(change(mixin("net.minecraft.core.world.Other"), "Redirect", "save", call)) == null;
        var overwrite = mixin(world);
        overwrite
                .visitMethod(ACC_PUBLIC, "load", "()V", null, null)
                .visitAnnotation("Lorg/spongepowered/asm/mixin/Overwrite;", false);
        mods.changes.addAll(ModCompatibility.changes("c", overwrite));
        assert "c".equals(mods.clash(change(mixin(world), "Inject", "load", null)));
        assert "*"
                .equals(ModCompatibility.changes("d", change(mixin(world), "Inject", "/^set.*/", null))
                        .get(0)
                        .method());
        assert ModCompatibility.contains(new byte[] {1, 2, 3, 4}, new byte[] {3, 4})
                && !ModCompatibility.contains(new byte[] {1, 2, 3}, new byte[] {3, 4});

        // Load the rewritten binding for real. Its initializer would look for a driver.
        int served = 0;
        for (String name : List.of("GL11", "GL11C", "GL14", "GL15C", "GL20", "GL30", "GL41", "GL46")) {
            var node = new ClassNode();
            try (var in = CompatTests.class.getResourceAsStream("/org/lwjgl/opengl/" + name + ".class")) {
                new ClassReader(in).accept(node, ClassReader.SKIP_FRAMES);
            }
            OpenGlCallRewriter.bridge(node);
            for (var method : node.methods) {
                if (!method.name.startsWith("gl")) continue;
                assert (method.access & ACC_NATIVE) == 0;
                boolean goes = false;
                for (var instruction : method.instructions)
                    if (instruction instanceof MethodInsnNode m
                            && m.owner.equals("dev/kxnar/bta/vulkan/OpenGlOnVulkan")) goes = true;
                assert goes == OpenGlCallRewriter.supports(method.name, method.desc);
                if (goes) served++;
            }
            var out = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS) {
                @Override
                protected String getCommonSuperClass(String a, String b) {
                    return "java/lang/Object";
                }
            };
            node.accept(out);
            var type = new ClassLoader(CompatTests.class.getClassLoader()) {
                Class<?> define(byte[] code) {
                    return defineClass(null, code, 0, code.length);
                }
            }.define(out.toByteArray());
            if (!name.equals("GL11C")) continue;
            Class.forName(type.getName(), true, type.getClassLoader());
            try {
                type.getMethod("glLineWidth", float.class).invoke(null, 1f);
                throw new AssertionError("missing function accepted");
            } catch (InvocationTargetException e) {
                assert e.getCause() instanceof UnsupportedOperationException;
            }
        }
        assert served > 100 : served;
        for (String need : List.of(
                "glLogicOp(I)V",
                "glBlendFuncSeparate(IIII)V",
                "glGetIntegerv(I[I)V",
                "glReadPixels(IIIIIILjava/nio/ByteBuffer;)V"))
            assert OpenGlCallRewriter.supports(need.substring(0, need.indexOf('(')), need.substring(need.indexOf('(')))
                    : need;
        System.out.println("Mod examination and " + served + " bridged OpenGL functions passed");
    }
}
