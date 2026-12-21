package dev.kxnar.bta;

import java.util.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * The pinned HUD exposes most of its components as methods. Its live F3
 * text producer is the exception. Give just that block a callable boundary,
 * keeping translations, hardware queries and exception handling in the client.
 * This runs before Vulkan lowering, so the inspector also uses the device.
 */
final class Inspector {
    private Inspector() {}
    static void attach(ClassNode owner) {
        MethodNode src=null,dst=null;
        for (var m:owner.methods) {
            if (m.name.equals("renderGameOverlay") && m.desc.equals("(FZII)V")) src=m;
            if (m.name.equals("opt$inspect") && m.desc.equals("(Lnet/minecraft/core/lang/I18n;II)V")) dst=m;
        }
        if (src==null || dst==null) throw new IllegalStateException("Missing pinned HUD inspector");
        AbstractInsnNode first=null,exit=null;
        for (var op:src.instructions) {
            if (op instanceof MethodInsnNode call && call.owner.equals(owner.name)
                    && call.name.equals("drawRecordPlayingOverlay") && call.desc.equals("(IIF)V"))
                first=op.getNext();
            if (op instanceof FieldInsnNode read && read.getOpcode()==GETSTATIC
                    && read.name.equals("KEY_TOGGLE_TEXTURE_ATLAS") && first!=null) { exit=op; break; }
        }
        if (first==null || exit==null) throw new IllegalStateException("Missing HUD inspector boundary");
        var labels=new IdentityHashMap<LabelNode,LabelNode>();
        for (var op=first;op!=exit;op=op.getNext())
            if (op instanceof LabelNode label) labels.put(label,new LabelNode());
        var block=new InsnList();
        // Only I18n and the two dimensions are live across the boundary.
        for (int i=1;i<=3;i++) {
            block.add(new VarInsnNode(i==1?ALOAD:ILOAD,i));
            block.add(new VarInsnNode(i==1?ASTORE:ISTORE,i+4));
        }
        for (var op=first;op!=exit;op=op.getNext()) {
            if (op instanceof LineNumberNode || op instanceof FrameNode) continue;
            if (op instanceof JumpInsnNode jump && !labels.containsKey(jump.label))
                throw new IllegalStateException("Escape from HUD inspector");
            block.add(op.clone(labels));
        }
        block.add(new InsnNode(RETURN));
        dst.instructions=block;
        dst.localVariables=null;
        dst.tryCatchBlocks.clear();
        for (var handler:src.tryCatchBlocks) if (labels.containsKey(handler.start))
            dst.tryCatchBlocks.add(new TryCatchBlockNode(labels.get(handler.start),labels.get(handler.end),
                    labels.get(handler.handler),handler.type));
        dst.maxStack=src.maxStack;
        dst.maxLocals=src.maxLocals;
    }
}
