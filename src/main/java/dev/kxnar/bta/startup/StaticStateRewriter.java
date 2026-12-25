package dev.kxnar.bta.startup;

import dev.kxnar.bta.mesh.MeshScratch;
import dev.kxnar.bta.threads.Worker;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.render.LightingCache;
import net.minecraft.client.render.block.model.RenderBlocks;
import net.minecraft.core.block.BlockLogicFallingBlock;
import net.minecraft.core.block.BlockLogicLeavesBase;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.TilePos;
import org.joml.Vector2f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

/**
 * BTA keeps a little decoration state in static and singleton fields. The
 * class transformer routes each access through here: the game thread keeps the
 * original field and every worker has its own copy.
 */
public final class StaticStateRewriter {
    private StaticStateRewriter() {}

    private static final String BLOCK = "net/minecraft/core/block/";
    private static final String SELF = "dev/kxnar/bta/startup/StaticStateRewriter";
    private static final String INTS = "Lit/unimi/dsi/fastutil/ints/IntArrayList;";
    private static final String LONGS = "Lit/unimi/dsi/fastutil/longs/Long2IntOpenHashMap;";
    // Reads of these fields pass the original value and may get another one back.
    private static final Map<String, String> SWAPPED = Map.of(
            BLOCK + "BlockLogicFluidFlowing.MAP_1", "[I",
            BLOCK + "BlockLogicFluidFlowing.BUF_1", INTS,
            BLOCK + "BlockLogicFluidFlowing.BUF_2", INTS,
            BLOCK + "BlockLogicThermalVent.STACKED_VENT_OWNERS", LONGS);
    // Scratch objects of the block models. The declaring class is not always the
    // one that javac names, so renderBlocks goes by its type.
    private static final String MODEL = "net/minecraft/client/render/block/model/";
    private static final String MOJANG = "org/useless/dragonfly/models/block/mojang/StaticBlockModelMojang.";
    private static final Map<String, String> MODELS = Map.ofEntries(
            Map.entry(MOJANG + "LIGHTING_CACHE", "lighting"),
            Map.entry(MOJANG + "vertPos", "vertex"),
            Map.entry(MOJANG + "faceVec", "face"),
            Map.entry(MOJANG + "vertUV", "uv"),
            Map.entry(MODEL + "generic/BlockModelGeneric.queryPos", "cullPos"),
            Map.entry(MODEL + "generic/BlockModelGenericSlab.queryPos", "slabPos"),
            Map.entry(MODEL + "generic/BlockModelGenericLayer.queryPos", "layerPos"),
            Map.entry(MODEL + "generic/BlockModelGenericMatcher.random", "random"),
            Map.entry(MODEL + "BlockModelFluid.random", "random"),
            Map.entry(MODEL + "BlockModelFluid.br", "br"),
            Map.entry(MODEL + "BlockModelFluid.bl", "bl"),
            Map.entry(MODEL + "BlockModelFluid.tr", "tr"),
            Map.entry(MODEL + "BlockModelFluid.a", "a"),
            Map.entry(MODEL + "BlockModelFluid.b", "b"),
            Map.entry(MODEL + "BlockModelFluid.norm", "normal"));

    private static String model(FieldInsnNode field) {
        if (field.name.equals("renderBlocks") && field.desc.equals("L" + MODEL + "RenderBlocks;")) return "blocks";
        if (field.name.equals("queryPos") && field.owner.startsWith(MODEL + "generic/BlockModelGenericPortal"))
            return "portalPos";
        return MODELS.get(field.owner + "." + field.name);
    }

    private static final Map<String, String> SWAPPERS =
            Map.of("MAP_1", "map", "BUF_1", "holes", "BUF_2", "walls", "STACKED_VENT_OWNERS", "vents");
    private static final Set<String> FLAGS =
            Set.of(BLOCK + "BlockLogicFallingBlock.fallInstantly", BLOCK + "BlockLogicLeavesBase.enableDecay");

    /** Rewrites one class. Returns the number of changed instructions. */
    public static int rewrite(ClassNode node) {
        int changed = 0;
        for (var method : node.methods) {
            if (method.name.equals("<clinit>")) continue;
            for (var op : method.instructions.toArray()) {
                if (!(op instanceof FieldInsnNode field)) continue;
                String key = field.owner + "." + field.name, model = model(field);
                if (model != null) {
                    if (field.getOpcode() != Opcodes.GETSTATIC && field.getOpcode() != Opcodes.GETFIELD) continue;
                    method.instructions.insert(
                            op,
                            new MethodInsnNode(
                                    Opcodes.INVOKESTATIC, SELF, model, "(" + field.desc + ")" + field.desc, false));
                    changed++;
                    continue;
                }
                if (FLAGS.contains(key)) {
                    String name = field.name.equals("fallInstantly") ? "fall" : "decay";
                    method.instructions.set(
                            op,
                            new MethodInsnNode(
                                    Opcodes.INVOKESTATIC,
                                    SELF,
                                    name,
                                    field.getOpcode() == Opcodes.GETSTATIC ? "()Z" : "(Z)V",
                                    false));
                } else if (SWAPPED.containsKey(key) && field.getOpcode() == Opcodes.GETSTATIC) {
                    method.instructions.insert(
                            op,
                            new MethodInsnNode(
                                    Opcodes.INVOKESTATIC,
                                    SELF,
                                    SWAPPERS.get(field.name),
                                    "(" + field.desc + ")" + field.desc,
                                    false));
                } else if (field.owner.equals(BLOCK + "BlockLogicFluidFlowing")
                        && (field.name.equals("x") || field.name.equals("z"))
                        && field.desc.equals("I")) {
                    boolean x = field.name.equals("x");
                    // The scan cursor is private to one flow computation, so the
                    // game thread can use a slot of its own as well.
                    method.instructions.set(
                            op,
                            new MethodInsnNode(
                                    Opcodes.INVOKESTATIC,
                                    SELF,
                                    x ? "fluidX" : "fluidZ",
                                    field.getOpcode() == Opcodes.GETSTATIC ? "()I" : "(I)V",
                                    false));
                } else if (field.owner.equals(BLOCK + "BlockLogicFluidFlowing") && field.name.equals("maxCount")) {
                    method.instructions.set(
                            op,
                            new MethodInsnNode(
                                    Opcodes.INVOKESTATIC,
                                    SELF,
                                    "fluidCount",
                                    field.getOpcode() == Opcodes.GETFIELD
                                            ? "(Ljava/lang/Object;)I"
                                            : "(Ljava/lang/Object;I)V",
                                    false));
                } else if (field.owner.equals("net/minecraft/core/NextTickListEntry") && field.name.equals("counter")) {
                    method.instructions.set(op, call("tickId", field, "J"));
                } else if (field.owner.equals("net/minecraft/core/entity/Entity")
                        && field.name.equals("entityCounter")) {
                    method.instructions.set(op, call("entityId", field, "I"));
                } else if (field.owner.equals("net/minecraft/core/world/chunk/Chunk")
                        && field.name.equals("isLit")
                        && field.getOpcode() == Opcodes.PUTSTATIC) {
                    method.instructions.set(op, call("lit", field, "Z"));
                } else continue;
                changed++;
            }
        }
        return changed;
    }

    private static MethodInsnNode call(String name, FieldInsnNode field, String type) {
        return new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                SELF,
                name,
                field.getOpcode() == Opcodes.GETSTATIC ? "()" + type : "(" + type + ")V",
                false);
    }

    private static long gameTick;
    /** Only ever compared between entries of one world. */
    public static long tickId() {
        var w = Worker.current();
        return w == null ? gameTick : w.tick;
    }

    public static void tickId(long v) {
        var w = Worker.current();
        if (w == null) gameTick = v;
        else w.tick = v;
    }

    private static int gameEntity;
    private static final AtomicInteger ENTITIES = new AtomicInteger(1 << 30);

    public static int entityId() {
        return Worker.current() == null ? gameEntity : ENTITIES.getAndIncrement();
    }

    public static void entityId(int v) {
        if (Worker.current() == null) gameEntity = v;
    }

    /** The mesh build in progress on the game thread watches this flag. */
    public static void lit(boolean value) {
        if (Worker.current() == null) Chunk.isLit = value;
    }

    public static boolean fall() {
        Worker w = Worker.current();
        return w != null && w.fall || BlockLogicFallingBlock.fallInstantly;
    }

    public static void fall(boolean value) {
        Worker w = Worker.current();
        if (w == null) BlockLogicFallingBlock.fallInstantly = value;
        else w.fall = value;
    }

    public static boolean decay() {
        Worker w = Worker.current();
        return w == null ? BlockLogicLeavesBase.enableDecay : w.decay;
    }

    public static void decay(boolean value) {
        Worker w = Worker.current();
        if (w == null) BlockLogicLeavesBase.enableDecay = value;
        else w.decay = value;
    }

    public static int[] map(int[] original) {
        var w = Worker.current();
        return w == null ? original : w.fluidMap;
    }

    public static IntArrayList holes(IntArrayList original) {
        var w = Worker.current();
        return w == null ? original : w.holes;
    }

    public static IntArrayList walls(IntArrayList original) {
        var w = Worker.current();
        return w == null ? original : w.walls;
    }

    public static Long2IntOpenHashMap vents(Long2IntOpenHashMap original) {
        var w = Worker.current();
        return w == null ? original : w.vents;
    }

    private static int gameX, gameZ, gameCount;

    public static int fluidX() {
        var w = Worker.current();
        return w == null ? gameX : w.fluidX;
    }

    public static int fluidZ() {
        var w = Worker.current();
        return w == null ? gameZ : w.fluidZ;
    }

    public static void fluidX(int v) {
        var w = Worker.current();
        if (w == null) gameX = v;
        else w.fluidX = v;
    }

    public static void fluidZ(int v) {
        var w = Worker.current();
        if (w == null) gameZ = v;
        else w.fluidZ = v;
    }

    public static int fluidCount(Object logic) {
        var w = Worker.current();
        return w == null ? gameCount : w.fluidCount;
    }

    public static void fluidCount(Object logic, int v) {
        var w = Worker.current();
        if (w == null) gameCount = v;
        else w.fluidCount = v;
    }

    private static MeshScratch mesh() {
        var w = Worker.current();
        return w == null ? null : MeshScratch.of(w);
    }

    public static RenderBlocks blocks(RenderBlocks original) {
        var s = mesh();
        return s == null ? original : s.blocks;
    }

    public static LightingCache lighting(LightingCache original) {
        var s = mesh();
        return s == null ? original : s.lighting;
    }

    public static TilePos cullPos(TilePos original) {
        var s = mesh();
        return s == null ? original : s.cullPos;
    }

    public static TilePos slabPos(TilePos original) {
        var s = mesh();
        return s == null ? original : s.slabPos;
    }

    public static TilePos layerPos(TilePos original) {
        var s = mesh();
        return s == null ? original : s.layerPos;
    }

    public static TilePos portalPos(TilePos original) {
        var s = mesh();
        return s == null ? original : s.portalPos;
    }

    public static Vector3d vertex(Vector3d original) {
        var s = mesh();
        return s == null ? original : s.vertex;
    }

    public static Vector3f face(Vector3f original) {
        var s = mesh();
        return s == null ? original : s.face;
    }

    public static Vector2f uv(Vector2f original) {
        var s = mesh();
        return s == null ? original : s.uv;
    }

    public static Vector3d br(Vector3d original) {
        var s = mesh();
        return s == null ? original : s.br;
    }

    public static Vector3d bl(Vector3d original) {
        var s = mesh();
        return s == null ? original : s.bl;
    }

    public static Vector3d tr(Vector3d original) {
        var s = mesh();
        return s == null ? original : s.tr;
    }

    public static Vector3d a(Vector3d original) {
        var s = mesh();
        return s == null ? original : s.a;
    }

    public static Vector3d b(Vector3d original) {
        var s = mesh();
        return s == null ? original : s.b;
    }

    public static Vector3d normal(Vector3d original) {
        var s = mesh();
        return s == null ? original : s.normal;
    }

    public static Random random(Random original) {
        var s = mesh();
        return s == null ? original : s.random;
    }
}
