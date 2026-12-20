package fixture;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.World;
import net.minecraft.core.world.lighting.*;

/** Pop one box at a time so a wall-clock checkpoint cannot hide transient differences. */
final class LightTrace {
    /** Repeated sky darkening and emitted light removal, including dirty meshes. */
    static void trial(Minecraft mc) throws Exception {
        World world=mc.currentWorld;
        var engine=new LightingEngineLegacy(world);
        List<?> dirty=(List<?>)Scenario.field(mc.renderGlobal,"dirtyChunks");
        int[] keys={-16,-6,0,15};
        for (int pass=0;pass<4;pass++) {
            var hash=java.security.MessageDigest.getInstance("SHA-256");
            if (!dirty.isEmpty() || engine.pendingUpdates()!=0 || world.getLightingEngine().pendingUpdates()!=0)
                throw new AssertionError("backlog before light trial");
            org.lwjgl.opengl.GL41.glFinish();
            long start=System.nanoTime(), deadline=start+20_000_000_000L;
            for (int repeat=0;repeat<6;repeat++) for (int x : keys) for (int z : keys) {
                int y=95+(repeat&1);
                for (LightLayer layer : LightLayer.values()) {
                    int before=world.getSavedLightValue(layer,x,y,z);
                    world.setLightValue(layer,x,y,z,before==0 ? 11 : 0);
                    engine.scheduleLightingUpdate(layer,x-2,y-2,z-2,x+2,y+2,z+2);
                    while (engine.updatingLighting()) if (System.nanoTime()>deadline)
                        throw new AssertionError("light timeout");
                    if (world.getSavedLightValue(layer,x,y,z)!=before || engine.pendingUpdates()!=0)
                        throw new AssertionError("unsettled light");
                }
            }
            int rebuilds=0;
            while (!dirty.isEmpty()) {
                if (++rebuilds>4096 || System.nanoTime()>deadline) throw new AssertionError("dirty mesh timeout");
                mc.renderGlobal.updateDirtyChunks(mc.activeCamera);
            }
            org.lwjgl.opengl.GL41.glFinish();
            long elapsed=System.nanoTime()-start;
            if (rebuilds==0 || world.getLightingEngine().pendingUpdates()!=0 || engine.pendingUpdates()!=0)
                throw new AssertionError("missing work or light left over");
            for (LightLayer layer : LightLayer.values())
                for (int x=-30;x<30;x++) for (int z=-30;z<30;z++) for (int y=80;y<112;y++)
                    hash.update((byte)world.getSavedLightValue(layer,x,y,z));
            System.out.println("LIGHTWORK "+pass+" "+elapsed+" "+java.util.HexFormat.of().formatHex(hash.digest())
                    +" rebuildPasses="+rebuilds);
        }
    }

    static void verify(Minecraft mc) throws Exception {
        Checks trace = new Checks();
        var out = trace.data;
        World world = mc.currentWorld;
        var engine = new LightingEngineLegacy(world);
        List<?> boxes = (List<?>)Scenario.field(engine, "lightingToUpdate");
        var type = Class.forName("net.minecraft.core.world.lighting.LightingEngineLegacy$LightUpdate");
        var apply = type.getDeclaredMethod("performLightUpdate", LightingEngine.class, World.class);
        apply.setAccessible(true);
        var bounds = new java.lang.reflect.Field[6];
        String[] names = {"minX","minY","minZ","maxX","maxY","maxZ"};
        for (int i = 0; i < bounds.length; i++) {
            bounds[i] = type.getDeclaredField(names[i]);
            bounds[i].setAccessible(true);
        }
        int steps = 0;
        for (var layer : LightLayer.values()) {
            int x = layer == LightLayer.Block ? -16 : 16;
            int z = -1;
            int original = world.getSavedLightValue(layer, x, 95, z);
            int changed = original == 0 ? 11 : 0;
            world.setLightValue(layer, x, 95, z, changed);
            if (world.getSavedLightValue(layer, x, 95, z) != changed) throw new AssertionError("seed light");
            engine.scheduleLightingUpdate(layer, x-2, 93, z-2, x+2, 97, z+2);
            while (!boxes.isEmpty()) {
                if (++steps > 50000) throw new AssertionError("light did not settle");
                Object box = boxes.remove(boxes.size()-1);
                for (var field : bounds) out.writeInt(field.getInt(box));
                apply.invoke(box, engine, world);
                out.writeInt(boxes.size());
                for (int dx = -1; dx <= 1; dx++) for (int dz = 0; dz <= 1; dz++)
                    out.writeByte(world.getSavedLightValue(layer, x+dx, 95, z+dz));
            }
            for (int dx = -12; dx <= 12; dx++) for (int dz = -12; dz <= 12; dz++)
                for (int y = 83; y <= 107; y++)
                    out.writeByte(world.getSavedLightValue(layer, x+dx, y, z+dz));
            if (world.getSavedLightValue(layer, x, 95, z) != original) throw new AssertionError("light residue");
        }
        trace.report("propagation-" + steps);
    }
}
