package dev.kxnar.bta.audio;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Replaces {@code new byte[convertedBufferSize]} in the OGG decoder with {@link PcmPages#packet}.
 *
 * Mixin can redirect the creation of an object or of an array of objects, but not of a primitive array, so
 * this changes the one instruction directly. If the code is not what we expect, it stays as it is.
 */
public final class PacketBufferRewriter {
    private PacketBufferRewriter() {}

    public static void rewrite(ClassNode node) {
        for (var method : node.methods) {
            if (!method.name.equals("decodeCurrentPacket") || !method.desc.equals("()[B")) continue;
            for (var instruction : method.instructions) {
                if (!isPacketBuffer(node, instruction)) continue;
                method.instructions.set(
                        instruction,
                        new MethodInsnNode(
                                Opcodes.INVOKESTATIC, "dev/kxnar/bta/audio/PcmPages", "packet", "(I)[B", false));
                return;
            }
        }
    }

    /** Whether this is the new array in {@code byte[] buffer = new byte[convertedBufferSize]}. */
    private static boolean isPacketBuffer(ClassNode node, AbstractInsnNode instruction) {
        return instruction instanceof IntInsnNode array
                && array.getOpcode() == Opcodes.NEWARRAY
                && array.operand == Opcodes.T_BYTE
                && array.getPrevious() instanceof FieldInsnNode size
                && size.getOpcode() == Opcodes.GETFIELD
                && size.owner.equals(node.name)
                && size.name.equals("convertedBufferSize")
                && size.desc.equals("I")
                && array.getNext() instanceof VarInsnNode store
                && store.getOpcode() == Opcodes.ASTORE
                && store.var == 1;
    }
}
