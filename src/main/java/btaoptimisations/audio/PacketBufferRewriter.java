package btaoptimisations.audio;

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
 * <p>Yes, a whole fucking class of bytecode surgery for one instruction. Mixin can redirect {@code new} for objects and for
 * arrays of objects, but not for an array of bytes. If the code looks different from what this expects, it stays as it is.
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
                                Opcodes.INVOKESTATIC, "btaoptimisations/audio/PcmPages", "packet", "(I)[B", false));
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
