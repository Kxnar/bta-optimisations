package fixture;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.World;
import net.minecraft.core.world.lighting.*;

/** Pop one box at a time so a wall-clock checkpoint cannot hide transient differences. */
final class LightTrace {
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
