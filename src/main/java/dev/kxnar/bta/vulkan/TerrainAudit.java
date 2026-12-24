package dev.kxnar.bta.vulkan;

import dev.kxnar.bta.mesh.VisibleSections;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import org.joml.Vector3d;

/** With btaopt.audit, looks for holes: drawing every section again, seen or not, must not change any depth. */
final class TerrainAudit {
    private TerrainAudit() {}

    private static final int MOST_MESSAGES = 20;
    private static int checks, failures;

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

        if (++checks == 100) System.out.println("AUDIT complete terrain=100");
        int first = before.mismatch(after);
        if (first < 0 || ++failures > MOST_MESSAGES) return;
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
