package dev.kxnar.bta.mesh;

import static dev.kxnar.bta.mesh.SectionQuadBuilder.Y;
import static dev.kxnar.bta.mesh.SectionQuadBuilder.Z;

import dev.kxnar.bta.world.BlockCells;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import net.minecraft.client.render.block.model.BlockModel;
import net.minecraft.client.render.block.model.BlockModelDispatcher;
import net.minecraft.client.render.block.model.BlockModelEmpty;
import net.minecraft.client.render.block.model.BlockModelFluid;
import net.minecraft.client.render.block.model.generic.BlockModelGeneric;
import net.minecraft.client.render.texture.stitcher.IconCoordinate;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.BlockLogic;
import net.minecraft.core.block.BlockLogicAir;
import net.minecraft.core.block.BlockLogicFluidFlowing;
import net.minecraft.core.block.BlockLogicFluidStill;
import net.minecraft.core.block.BlockLogicGlowStone;
import net.minecraft.core.block.BlockLogicLeavesBase;
import net.minecraft.core.block.BlockLogicRubyglass;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.material.Materials;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.pos.TilePosc;
import org.useless.dragonfly.data.block.mojang.CompiledBlockModelMojangData;
import org.useless.dragonfly.models.block.mojang.StaticBlockModelMojang;

/** Convert only the exact, untinted, non-emissive opaque cube path to immutable vertices. */
public final class CubeModels {
    private CubeModels() {}

    record Vertex(float x, float y, float z, float u, float v) {}

    /** Steps are in the padded arrays of {@link SectionQuadBuilder}. */
    record Face(int step, int up, int left, byte nx, byte ny, byte nz, List<Vertex> corners) {}

    public record Shape(boolean ambient, List<Face> faces) {}

    private static volatile long epoch = 1;
    /** Changes whenever block models or atlas coordinates do. */
    public static long epoch() {
        return epoch;
    }

    public static void invalidate() {
        MeshScheduler.stopAll();
        epoch++;
    }

    private static final ClassValue<Boolean> ORDINARY = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                return type.getMethod("getAmbientOcclusionStrength", WorldSource.class, TilePosc.class)
                                        .getDeclaringClass()
                                == BlockLogic.class
                        && type.getMethod("isSolidRender").getDeclaringClass() == BlockLogic.class;
            } catch (ReflectiveOperationException unsupported) {
                return false;
            }
        }
    };

    /** The class that decides how much shade a block casts. */
    private static final ClassValue<Class<?>> SHADE = new ClassValue<>() {
        @Override
        protected Class<?> computeValue(Class<?> type) {
            try {
                return type.getMethod("getAmbientOcclusionStrength", WorldSource.class, TilePosc.class)
                        .getDeclaringClass();
            } catch (ReflectiveOperationException unsupported) {
                return void.class;
            }
        }
    };

    private static final ThreadLocal<Cache> CACHE = ThreadLocal.withInitial(Cache::new);

    /** Per-thread epoch-validated cache of block opacity and baked cube templates. */
    public static final class Cache {
        static final byte UNKNOWN = 0, CUBE = 1, OPAQUE_BASE = 2, OPAQUE_SUB = 3, OTHER = 4, AIR_LIKE = 5;
        private long epoch = Long.MIN_VALUE;
        private boolean airOk;
        // The mixed and opaque paths bake the same immutable face records.
        // Intern only for this atlas epoch and only on the model owner.
        private final HashMap<Face, Face> faces = new HashMap<>();

        private Face share(Face face) {
            if (faces.size() >= 8192) return face;
            Face previous = faces.putIfAbsent(face, face);
            return previous == null ? face : previous;
        }

        final byte[] kind = new byte[BlockCells.ID_COUNT];
        final Shape[] shapes = new Shape[BlockCells.ID_COUNT];
        final BlockModel<?>[] models = new BlockModel<?>[BlockCells.ID_COUNT];
        final byte[] layer = new byte[BlockCells.ID_COUNT];
        final byte[] cullable = new byte[BlockCells.ID_COUNT];
        /** TILE, HOLLOW and FOREIGN. */
        final byte[] flags = new byte[BlockCells.ID_COUNT];

        static final byte TILE = 1, HOLLOW = 2, FOREIGN = 4;
        /** What the block does to the light of the faces around it. */
        final byte[] traits = new byte[BlockCells.ID_COUNT];

        static final byte SOLID = 1, OPAQUE = 2, INTERIOR = 4, DARK = 8, LEAFY = 16, MYSTERY = 32;
        boolean mysteries;
        /** Blocks with the same positive number are one body of fluid. WALL covers the sides and the bottom of any fluid. */
        final byte[] fluid = new byte[BlockCells.ID_COUNT];

        static final byte WALL = -1;
        private final ArrayList<Object> fluids = new ArrayList<>();

        /** What BlockModelFluid asks its neighbours before it draws a side. */
        private byte fluid(Block<?> block, BlockModel<?> model) {
            var logic = block.getLogic();
            if (block.getClass() != Block.class || !known(logic)) return 0;
            var material = block.getMaterial();
            if (model != null
                    && model.getClass() == BlockModelFluid.class
                    && (logic.getClass() == BlockLogicFluidStill.class
                            || logic.getClass() == BlockLogicFluidFlowing.class)) {
                int at = fluids.indexOf(material);
                if (at < 0) {
                    at = fluids.size();
                    fluids.add(material);
                }
                return at < 100 ? (byte) (at + 1) : 0;
            }
            return block.isSolidRender() && material != Materials.ICE ? WALL : 0;
        }

        public boolean ready(long current) {
            if (epoch != current) {
                faces.clear();
                Arrays.fill(kind, UNKNOWN);
                Arrays.fill(shapes, null);
                Arrays.fill(models, null);
                Arrays.fill(layer, (byte) 0);
                Arrays.fill(cullable, (byte) 0);
                Arrays.fill(flags, (byte) 0);
                Arrays.fill(fluid, (byte) 0);
                fluids.clear();
                airOk = air();
                epoch = current;
            }
            return airOk;
        }

        public byte classify(int id) {
            byte k = kind[id];
            if (k != UNKNOWN) return k;
            return resolve(id);
        }

        private byte resolve(int id) {
            var block = Blocks.getBlock(id);
            if (block == null || block.id() != id) {
                layer[id] = 3;
                flags[id] = FOREIGN;
                cullable[id] = 2;
                traits[id] = MYSTERY;
                mysteries = true;
                return kind[id] = OTHER;
            }
            traits[id] = traits(block);
            if ((traits[id] & MYSTERY) != 0) mysteries = true;
            var model = BlockModelDispatcher.getInstance().getDispatch(block);
            models[id] = model;
            fluid[id] = fluid(block, model);
            int l = model == null ? 3 : model.renderLayer();
            layer[id] = (byte) (l == 0 ? 1 : l == 1 ? 2 : 3);
            flags[id] = (byte) ((block.isEntityTile() ? TILE : 0)
                    | (model != null && model.getClass() == BlockModelEmpty.class ? HOLLOW : 0)
                    | (known(model) && known(block) && known(block.getLogic()) ? 0 : FOREIGN));
            boolean isCullable = model != null
                    && model.getClass() == BlockModelGeneric.class
                    && ((BlockModelGeneric<?>) model).block == block
                    && ((BlockModelGeneric<?>) model).staticModel.getClass() == StaticBlockModelMojang.class
                    && ((BlockModelGeneric<?>) model).staticModel instanceof CompiledModelView view
                    && view.btaopt$cullable();
            cullable[id] = (byte) (isCullable ? 1 : 2);
            if (id == 0) return kind[0] = AIR_LIKE;
            if (!opaque(block)) {
                if (block.getClass() == Block.class
                        && !block.solid()
                        && !block.isSolidRender()
                        && !block.isLitInteriorSurface
                        && block.emission == 0
                        && SHADE.get(block.getLogic().getClass()) == BlockLogic.class) return kind[id] = AIR_LIKE;
                return kind[id] = OTHER;
            }
            Shape shape = bake(block, model, epoch);
            if (shape != null && block.getClass() == Block.class) {
                shapes[id] = shape;
                return kind[id] = CUBE;
            }
            return kind[id] = block.getClass() == Block.class ? OPAQUE_BASE : OPAQUE_SUB;
        }

        private static byte traits(Block<?> block) {
            var logic = block.getLogic();
            if (!known(block) || !known(logic)) return MYSTERY;
            Class<?> shade = SHADE.get(logic.getClass());
            int t = (block.solid() ? SOLID : 0)
                    | (block.isSolidRender() ? OPAQUE : 0)
                    | (block.isLitInteriorSurface ? INTERIOR : 0);
            if (shade == BlockLogic.class) t |= logic.isSolidRender() ? DARK : 0;
            else if (shade == BlockLogicLeavesBase.class) t |= LEAFY;
            else if (shade != BlockLogicGlowStone.class && shade != BlockLogicRubyglass.class) return MYSTERY;
            return (byte) t;
        }

        public boolean isOpaque(int id) {
            if (id == 0) return false;
            byte k = kind[id];
            if (k == UNKNOWN) k = resolve(id);
            return k <= OPAQUE_SUB;
        }

        public Shape shape(int id) {
            byte k = kind[id];
            if (k == UNKNOWN) k = resolve(id);
            return k == CUBE ? shapes[id] : null;
        }
    }

    public static Cache cache() {
        return CACHE.get();
    }

    public static boolean opaque(Block<?> block) {
        return block != null
                && ORDINARY.get(block.getLogic().getClass())
                && block.solid()
                && !block.isLitInteriorSurface
                && block.isSolidRender();
    }

    /** Blocks and models from other mods may keep state of their own, so they stay on the game thread. */
    private static boolean known(Object object) {
        if (object == null) return false;
        String name = object.getClass().getName();
        return name.startsWith("net.minecraft.") || name.startsWith("org.useless.dragonfly.");
    }

    static boolean air() {
        var airModel = BlockModelDispatcher.getInstance().getDispatch(Blocks.AIR);
        return Blocks.getBlock(0) == Blocks.AIR
                && Blocks.AIR.getLogic().getClass() == BlockLogicAir.class
                && !Blocks.AIR.isEntityTile()
                && !Blocks.AIR.isLitInteriorSurface
                && !Blocks.AIR.solid()
                && !Blocks.AIR.isSolidRender()
                && airModel != null
                && airModel.getClass() == BlockModelEmpty.class
                && airModel.renderLayer() == 0
                && opaque(Blocks.STONE)
                && Blocks.STONE.getClass() == Block.class;
    }

    private static boolean unit(double p) {
        return p == 0.0 || p == 1.0;
    }

    private static int stride(float x, float y, float z) {
        int a = org.joml.Math.round(x), b = org.joml.Math.round(y), c = org.joml.Math.round(z);
        return Math.abs(a) + Math.abs(b) + Math.abs(c) == 1 ? a + b * Y + c * Z : 0;
    }

    static Shape bake(Block<?> block, BlockModel<?> model, long epoch) {
        if (!opaque(block)
                || block.emission != 0
                || block.isEntityTile()
                || model == null
                || model.getClass() != BlockModelGeneric.class
                || model.block != block) return null;
        var generic = (BlockModelGeneric<?>) model;
        if (generic.forceCullSelf
                || generic.renderLayer() != 0
                || generic.staticModel.getClass() != StaticBlockModelMojang.class
                || !(generic.staticModel instanceof CompiledModelView source)) return null;
        return source.btaopt$shape(epoch);
    }

    public static Shape template(CompiledBlockModelMojangData data) {
        if (data.elements.length != 1) return null;
        var element = data.elements[0];
        if (element.faces != 6
                || element.flip
                || element.sourceElement.rotation != null
                || element.lightEmission != 0
                || !element.shade
                || element.minX != 0
                || element.minY != 0
                || element.minZ != 0
                || element.maxX != 1
                || element.maxY != 1
                || element.maxZ != 1) return null;
        var faces = new ArrayList<Face>(6);
        int seen = 0;
        for (int f = 0; f < 6; f++) {
            var direction = element.directions[f];
            if (direction == null
                    || element.cullfaces[f] != direction
                    || element.tintIndices[f] >= 0
                    || (seen & 1 << direction.id) != 0) return null;
            seen |= 1 << direction.id;
            var up = element.faceUps[f];
            var left = element.faceLefts[f];
            var n = element.faceNormals[f];
            int step = stride(direction.offsetX(), direction.offsetY(), direction.offsetZ());
            int a = stride(up.x(), up.y(), up.z()), b = stride(left.x(), left.y(), left.z());
            if (step == 0
                    || a == 0
                    || b == 0
                    || Math.abs(a) == Math.abs(b)
                    || Math.abs(step) == Math.abs(a)
                    || Math.abs(step) == Math.abs(b)) return null;
            var icon = element.textures[f];
            if (icon == null || icon.getClass() != IconCoordinate.class) return null;
            var vertices = new ArrayList<Vertex>(4);
            for (int k = 4 * f; k < 4 * f + 4; k++) {
                var v = element.vertexPoses[k];
                if (!(unit(v.x()) && unit(v.y()) && unit(v.z()))) return null;
                var uv = element.vertexUvs[k];
                vertices.add(new Vertex(
                        (float) v.x(), (float) v.y(), (float) v.z(), (float) icon.getSubIconU(uv.x()), (float)
                                icon.getSubIconV(uv.y())));
            }
            faces.add(cache().share(new Face(
                    step, a, b, (byte) (n.x() * 127f), (byte) (n.y() * 127f), (byte) (n.z() * 127f), vertices)));
        }
        return new Shape(data.data.ambientOcclusion, faces);
    }
}
