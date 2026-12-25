package btaoptimisations.vulkan;

import btaoptimisations.mesh.VisibleSections;
import btaoptimisations.startup.Audit;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import org.joml.Vector3d;

/** For the {@link Audit}. Looks for holes: drawing every section again, seen or not, must not change any depth. */
final class TerrainAudit {
    private TerrainAudit() {}

    private static final int MAX_MESSAGES = 20;
    private static int failures;

    static void check(VisibleSections view, TerrainRegions regions, Vector3d camera) {
        view.takeBack();
        var depth = RenderTargets.current().depth;
        var before = read(depth);
        var all = new DrawList();
        for (int slot = 0; slot < view.solid.length; slot++) {
            if (view.solid[slot] != null) PlainTerrain.addSolid(all, view, regions, slot);
        }
        if (!VulkanRenderer.terrain.drawAll(all, camera)) PlainTerrain.draw(all, regions, camera);
        var after = read(depth);

        int first = before.mismatch(after);
        if (first < 0) Audit.check("depths of the terrain", true);
        if (first < 0 || ++failures > MAX_MESSAGES) return;
        System.out.printf(
                "[BTA Optimisations] Terrain is missing at pixel %d,%d: depth %f instead of %f, camera at %s%n",
                first % depth.width,
                first / depth.width,
                Float.intBitsToFloat(before.get(first)),
                Float.intBitsToFloat(after.get(first)),
                camera);
    }

    private static IntBuffer read(VulkanTexture depth) {
        var pixels = ByteBuffer.allocateDirect(depth.width * depth.height * Float.BYTES)
                .order(ByteOrder.nativeOrder());
        depth.read(0, 0, 0, depth.width, depth.height, pixels);
        return pixels.clear().asIntBuffer();
    }
}
