package dev.kxnar.bta.startup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.objectweb.asm.Opcodes.*;

import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.tree.ClassNode;

/** What the startup check makes of another mod's classes. */
class ModCompatibilityTest {
    private static final String INJECTION = "Lorg/spongepowered/asm/mixin/injection/";

    /** A mixin class for this class of the game. */
    private static ClassNode mixin(String target) {
        var node = new ClassNode();
        node.visit(V17, ACC_ABSTRACT, "other/Mixin", null, "java/lang/Object", null);
        node.visitAnnotation("Lorg/spongepowered/asm/mixin/Mixin;", false)
                .visitArray("targets")
                .visit(null, target);
        return node;
    }

    /** Adds one injection to it. The call is the instruction that it is about, or null for the start of the method. */
    private static ClassNode change(ClassNode node, String kind, String method, String call) {
        var note = node.visitMethod(ACC_PRIVATE, "change" + node.methods.size(), "()V", null, null)
                .visitAnnotation(INJECTION + kind + ";", true);
        note.visitArray("method").visit(null, method);
        var at = note.visitAnnotation("at", INJECTION + "At;");
        at.visit("value", call == null ? "HEAD" : "INVOKE");
        if (call != null) at.visit("target", call);
        return node;
    }

    private static final String WORLD = "net.minecraft.core.world.World", CALL = "Lnet/minecraft/A;b()V";

    private final ModCompatibility mods = new ModCompatibility();

    @BeforeEach
    void addMods() {
        mods.changes.addAll(ModCompatibility.changes("injects", change(mixin(WORLD), "Inject", "tick()V", null)));
        mods.changes.addAll(ModCompatibility.changes(
                "redirects", change(mixin(WORLD), "Redirect", "Lnet/minecraft/core/world/World;save(Z)V", CALL)));
        var overwrite = mixin(WORLD);
        overwrite
                .visitMethod(ACC_PUBLIC, "load", "()V", null, null)
                .visitAnnotation("Lorg/spongepowered/asm/mixin/Overwrite;", false);
        mods.changes.addAll(ModCompatibility.changes("overwrites", overwrite));
    }

    @Test
    void readsWhatAMixinChanges() {
        assertEquals(3, mods.changes.size());
        var inject = mods.changes.get(0);
        assertEquals("net/minecraft/core/world/World", inject.owner());
        assertEquals("tick", inject.method());
        var redirect = mods.changes.get(1);
        assertEquals("save", redirect.method());
        assertEquals(Set.of(CALL), redirect.calls());
        assertEquals("injects", mods.touches("net/minecraft/core/world/World", "tick"));
        assertNull(mods.touches("net/minecraft/core/world/World", "other"));
    }

    @Test
    void aPatternCountsAsAnyMethod() {
        var change = ModCompatibility.changes("a", change(mixin(WORLD), "Inject", "/^set.*/", null))
                .get(0);
        assertEquals("*", change.method());
    }

    @Test
    void injectionsLiveSideBySide() {
        assertNull(mods.clash(change(mixin(WORLD), "Inject", "tick", null)));
        assertNull(mods.clash(change(mixin(WORLD), "Inject", "save", null)));
        assertNull(mods.clash(change(mixin(WORLD), "Redirect", "save", "Lnet/minecraft/A;c()V")));
        assertNull(mods.clash(change(mixin("net.minecraft.core.world.Other"), "Redirect", "save", CALL)));
    }

    @Test
    void aLostInstructionOrMethodIsAClash() {
        assertEquals("redirects", mods.clash(change(mixin(WORLD), "Inject", "save", CALL)));
        assertEquals("redirects", mods.clash(change(mixin(WORLD), "Redirect", "save", CALL)));
        assertEquals("overwrites", mods.clash(change(mixin(WORLD), "Inject", "load", null)));
    }

    @Test
    void findsBytesInAClassFile() {
        assertTrue(ModCompatibility.contains(new byte[] {1, 2, 3, 4}, new byte[] {3, 4}));
        assertFalse(ModCompatibility.contains(new byte[] {1, 2, 3}, new byte[] {3, 4}));
    }
}
