package dev.kxnar.bta.mesh;

import java.util.ArrayList;
import net.minecraft.client.render.block.model.*;
import net.minecraft.client.render.block.model.generic.BlockModelGeneric;
import net.minecraft.core.block.*;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.pos.TilePosc;
import org.useless.dragonfly.models.block.mojang.StaticBlockModelMojang;

import static dev.kxnar.bta.mesh.Section.*;

/** Convert only the exact, untinted, non-emissive opaque cube path to immutable vertices. */
public final class Cubes {
    private Cubes() {}

    private static final ClassValue<Boolean> ORDINARY = new ClassValue<>() {
        @Override protected Boolean computeValue(Class<?> type) {
            try {
                return type.getMethod("getAmbientOcclusionStrength", WorldSource.class, TilePosc.class)
                        .getDeclaringClass() == BlockLogic.class
                    && type.getMethod("isSolidRender").getDeclaringClass() == BlockLogic.class;
            } catch (ReflectiveOperationException unsupported) { return false; }
        }
    };

    public static boolean opaque(Block<?> block) {
        return block != null && ORDINARY.get(block.getLogic().getClass()) && block.solid()
                && !block.isLitInteriorSurface && block.isSolidRender();
    }

    static boolean air() {
        return Blocks.getBlock(0) == Blocks.AIR && Blocks.AIR.getLogic().getClass() == BlockLogicAir.class
                && !Blocks.AIR.isEntityTile() && !Blocks.AIR.isLitInteriorSurface
                && !Blocks.AIR.solid() && !Blocks.AIR.isSolidRender()
                && BlockModelDispatcher.getInstance().getDispatch(Blocks.AIR).getClass() == BlockModelEmpty.class;
    }

    private static boolean unit(double p) { return p == 0.0 || p == 1.0; }

    private static int stride(float x, float y, float z) {
        int a = org.joml.Math.round(x), b = org.joml.Math.round(y), c = org.joml.Math.round(z);
        return Math.abs(a) + Math.abs(b) + Math.abs(c) == 1 ? a + b * Y + c * Z : 0;
    }

    static Shape bake(Block<?> block, BlockModel<?> model, long epoch) {
        if (!opaque(block) || block.emission != 0 || block.isEntityTile() || model == null
                || model.getClass() != BlockModelGeneric.class || model.block != block) return null;
        var generic = (BlockModelGeneric<?>)model;
        if (generic.forceCullSelf || generic.renderLayer() != 0
                || generic.staticModel.getClass() != StaticBlockModelMojang.class
                || !(generic.staticModel instanceof CompiledView source)) return null;
        return source.btaopt$shape(epoch);
    }

    public static Shape template(org.useless.dragonfly.data.block.mojang.CompiledBlockModelMojangData data) {
        if (data.elements.length != 1) return null;
        var element = data.elements[0];
        if (element.faces != 6 || element.flip || element.sourceElement.rotation != null
                || element.lightEmission != 0 || !element.shade || element.minX != 0 || element.minY != 0
                || element.minZ != 0 || element.maxX != 1 || element.maxY != 1 || element.maxZ != 1)
            return null;
        var faces = new ArrayList<Face>(6);
        int seen = 0;
        for (int f = 0; f < 6; f++) {
            var direction = element.directions[f];
            if (direction == null || element.cullfaces[f] != direction || element.tintIndices[f] >= 0
                    || (seen & 1 << direction.id) != 0) return null;
            seen |= 1 << direction.id;
            var up = element.faceUps[f];
            var left = element.faceLefts[f];
            var n = element.faceNormals[f];
            int step = stride(direction.offsetX(), direction.offsetY(), direction.offsetZ());
            int a = stride(up.x(), up.y(), up.z()), b = stride(left.x(), left.y(), left.z());
            if (step == 0 || a == 0 || b == 0 || Math.abs(a) == Math.abs(b)
                    || Math.abs(step) == Math.abs(a) || Math.abs(step) == Math.abs(b)) return null;
            var icon = element.textures[f];
            if (icon == null || icon.getClass() != net.minecraft.client.render.texture.stitcher.IconCoordinate.class)
                return null;
            var vertices = new ArrayList<Vertex>(4);
            for (int k = 4*f; k < 4*f + 4; k++) {
                var v = element.vertexPoses[k];
                if (!(unit(v.x()) && unit(v.y()) && unit(v.z()))) return null;
                var uv = element.vertexUvs[k];
                vertices.add(new Vertex((float)v.x(), (float)v.y(), (float)v.z(),
                        (float)icon.getSubIconU(uv.x()), (float)icon.getSubIconV(uv.y())));
            }
            faces.add(new Face(step, a, b, (byte)(n.x()*127f), (byte)(n.y()*127f), (byte)(n.z()*127f), vertices));
        }
        return new Shape(data.data.ambientOcclusion, faces);
    }
}
