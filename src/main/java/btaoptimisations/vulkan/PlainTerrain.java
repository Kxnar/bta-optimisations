package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.VulkanDevice.need;

import btaoptimisations.mesh.VisibleSections;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.renderer.Shaders;
import org.joml.Vector3d;

/**
 * Draws terrain with the shader that the game has set, for when {@link TerrainShaders} cannot stand in for that. All of
 * it goes in one draw per region, as each one needs another matrix.
 */
final class PlainTerrain {
    private PlainTerrain() {}

    /** Returns the number of draw calls. */
    static int drawSolid(VisibleSections view, TerrainRegions regions, Vector3d camera) {
        var list = new DrawList();
        for (int i = 0; i < view.visibleSolid.count; i++) addSolid(list, view, regions, view.visibleSolid.slots[i]);
        return draw(list, regions, camera);
    }

    static void addSolid(DrawList list, VisibleSections view, TerrainRegions regions, int slot) {
        var table = view.table;
        int instance = regions.instance(table.address(slot), table.x(slot), table.z(slot));
        list.add(0, table.quads(slot), instance, true);
    }

    /** The furthest first, for blending. */
    static int drawWater(VisibleSections view, TerrainRegions regions, Vector3d camera) {
        var list = new DrawList();
        var table = view.table;
        for (int i = view.visibleWater.count - 1; i >= 0; i--) {
            int slot = view.visibleWater.slots[i];
            int instance = regions.instance(view.waterAddress[slot], table.x(slot), table.z(slot));
            list.add(0, view.water[slot].quads, instance, true);
        }
        return draw(list, regions, camera);
    }

    static int draw(DrawList list, TerrainRegions regions, Vector3d camera) {
        int calls = 0;
        for (int region = 0; region < TerrainRegions.MAX_REGIONS; region++) {
            var drawsInRegion = onlyRegion(list, region);
            if (drawsInRegion.count == 0) continue;
            GLRenderer.pushFrame();
            GLRenderer.modelM4f().translate((float) (regions.x(region) - camera.x), (float) -camera.y, (float)
                    (regions.z(region) - camera.z));
            GLRenderer.globalSetUniforms(Shaders.TERRAIN);
            var program = OpenGlState.currentProgram();
            need(program != null && program.packetModule != 0, "terrain without its shader");
            long meshes = VulkanRenderer.terrain.buffer();
            VulkanRenderer.draws.drawQuads(program, meshes, drawsInRegion.words, drawsInRegion.count, 0);
            GLRenderer.popFrame();
            calls++;
        }
        return calls;
    }

    private static DrawList onlyRegion(DrawList list, int region) {
        var result = new DrawList();
        result.words = new int[list.count * DrawList.WORDS];
        for (int draw = 0; draw < list.count; draw++) {
            if (TerrainRegions.regionOf(list.instance(draw)) != region) continue;
            System.arraycopy(
                    list.words, draw * DrawList.WORDS, result.words, result.count++ * DrawList.WORDS, DrawList.WORDS);
        }
        return result;
    }
}
