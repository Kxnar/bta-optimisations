package btaoptimisations.startup;

import java.util.HashMap;
import java.util.Map;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

/**
 * Changes the bytecode of BTA's block, feature and model code so that several threads can run it at once.
 *
 * <p>That code keeps scratch values in static fields, or in fields of objects that exist only once. This replaces every
 * access to one of these fields with a call of a method in {@link btaoptimisations.threads.PerThreadState}, which has a copy
 * for each worker.
 *
 * <p>{@code StaticFieldsMixin} lists the classes to rewrite. To see the result, start the game with
 * {@code -Dmixin.debug.export=true}.
 */
final class StaticFieldRewriter {
    private static final String REPLACEMENTS = "btaoptimisations/threads/PerThreadState";
    private static final String BLOCK = "net/minecraft/core/block/";
    private static final String MODEL = "net/minecraft/client/render/block/model/";
    private static final String DRAGONFLY_MODEL = "org/useless/dragonfly/models/block/mojang/StaticBlockModelMojang";

    /**
     * Fields with an object that is never replaced, and the method for each. The instruction that reads the field stays, and
     * the method is called with the object. It returns either that or the one of this worker.
     */
    private static final Map<String, String> OBJECTS = new HashMap<>();
    /** Fields with a number or a boolean. Reads and writes become calls of the two methods with this name. */
    private static final Map<String, String> VALUES = new HashMap<>();

    static {
        String fluid = BLOCK + "BlockLogicFluidFlowing.";
        OBJECTS.put(fluid + "MAP_1", "fluidDistances");
        OBJECTS.put(fluid + "BUF_1", "fluidQueue1");
        OBJECTS.put(fluid + "BUF_2", "fluidQueue2");
        OBJECTS.put(BLOCK + "BlockLogicThermalVent.STACKED_VENT_OWNERS", "ventOwners");

        OBJECTS.put(DRAGONFLY_MODEL + ".LIGHTING_CACHE", "lightingCache");
        OBJECTS.put(DRAGONFLY_MODEL + ".vertPos", "vertexPosition");
        OBJECTS.put(DRAGONFLY_MODEL + ".faceVec", "faceVector");
        OBJECTS.put(DRAGONFLY_MODEL + ".vertUV", "vertexUv");
        OBJECTS.put(MODEL + "generic/BlockModelGeneric.queryPos", "genericQuery");
        OBJECTS.put(MODEL + "generic/BlockModelGenericSlab.queryPos", "slabQuery");
        OBJECTS.put(MODEL + "generic/BlockModelGenericLayer.queryPos", "layerQuery");
        OBJECTS.put(MODEL + "generic/BlockModelGenericMatcher.random", "modelRandom");
        OBJECTS.put(MODEL + "BlockModelFluid.random", "modelRandom");
        OBJECTS.put(MODEL + "BlockModelFluid.br", "fluidBr");
        OBJECTS.put(MODEL + "BlockModelFluid.bl", "fluidBl");
        OBJECTS.put(MODEL + "BlockModelFluid.tr", "fluidTr");
        OBJECTS.put(MODEL + "BlockModelFluid.a", "fluidA");
        OBJECTS.put(MODEL + "BlockModelFluid.b", "fluidB");
        OBJECTS.put(MODEL + "BlockModelFluid.norm", "fluidNormal");

        VALUES.put(fluid + "x", "fluidX");
        VALUES.put(fluid + "z", "fluidZ");
        VALUES.put(fluid + "maxCount", "fluidMaxCount");
        VALUES.put(BLOCK + "BlockLogicFallingBlock.fallInstantly", "fallInstantly");
        VALUES.put(BLOCK + "BlockLogicLeavesBase.enableDecay", "enableDecay");
        VALUES.put("net/minecraft/core/NextTickListEntry.counter", "tickCounter");
        VALUES.put("net/minecraft/core/entity/Entity.entityCounter", "entityCounter");
        // Only written to in the classes that this is for.
        VALUES.put("net/minecraft/core/world/chunk/Chunk.isLit", "chunkIsLit");
    }

    private StaticFieldRewriter() {}

    /** Rewrites one class. Returns the number of changed instructions. */
    static int rewrite(ClassNode node) {
        int changed = 0;
        for (var method : node.methods) {
            if (method.name.equals("<clinit>")) continue;
            for (var instruction : method.instructions.toArray()) {
                if (!(instruction instanceof FieldInsnNode field)) continue;
                boolean read = field.getOpcode() == Opcodes.GETSTATIC || field.getOpcode() == Opcodes.GETFIELD;
                String object = objectMethod(field), value = VALUES.get(field.owner + "." + field.name);
                if (object != null && read)
                    method.instructions.insert(field, call(object, "(" + field.desc + ")" + field.desc));
                else if (value != null) method.instructions.set(field, accessor(value, field, read));
                else continue;
                changed++;
            }
        }
        return changed;
    }

    private static String objectMethod(FieldInsnNode field) {
        // Several models inherit these two fields, and the instruction can name any of these classes as the owner.
        if (field.name.equals("renderBlocks") && field.desc.equals("L" + MODEL + "RenderBlocks;"))
            return "renderBlocks";
        if (field.name.equals("queryPos") && field.owner.startsWith(MODEL + "generic/BlockModelGenericPortal"))
            return "portalQuery";
        return OBJECTS.get(field.owner + "." + field.name);
    }

    private static MethodInsnNode accessor(String name, FieldInsnNode field, boolean read) {
        boolean isStatic = field.getOpcode() == Opcodes.GETSTATIC || field.getOpcode() == Opcodes.PUTSTATIC;
        // For a field of an object, that object is on the stack, so the method has to take it as its first argument.
        String owner = isStatic ? "" : "Ljava/lang/Object;";
        return call(name, read ? "(" + owner + ")" + field.desc : "(" + owner + field.desc + ")V");
    }

    private static MethodInsnNode call(String name, String descriptor) {
        return new MethodInsnNode(Opcodes.INVOKESTATIC, REPLACEMENTS, name, descriptor, false);
    }
}
