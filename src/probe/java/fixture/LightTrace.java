package fixture;

import java.lang.reflect.Field;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.lighting.LightingEngine;
import net.minecraft.core.world.lighting.LightingEngineLegacy;
import org.lwjgl.opengl.GL41;

/** Pop one box at a time so a wall-clock checkpoint cannot hide transient differences. */
final class LightTrace {
    static LightingEngineLegacy engine(World world) throws Exception {
        var active = world.getLightingEngine();
        if (active instanceof LightingEngineLegacy)
            return (LightingEngineLegacy)
                    active.getClass().getConstructor(World.class).newInstance(world);
        return new LightingEngineLegacy(world);
    }
    /** Repeated sky darkening and emitted light removal, including dirty meshes. */
    static void trial(Minecraft minecraft) throws Exception {
        World world = minecraft.currentWorld;
        var engine = engine(world);
        List<?> dirty = (List<?>) Scenario.field(minecraft.renderGlobal, "dirtyChunks");
        int[] keys = {-16, -6, 0, 15};
        for (int pass = 0; pass < 4; pass++) {
            var hash = MessageDigest.getInstance("SHA-256");
            if (!dirty.isEmpty()
                    || engine.pendingUpdates() != 0
                    || world.getLightingEngine().pendingUpdates() != 0)
                throw new AssertionError("backlog before light trial");
            GL41.glFinish();
            long start = System.nanoTime(), deadline = start + 20_000_000_000L;
            for (int repeat = 0; repeat < 6; repeat++)
                for (int x : keys)
                    for (int z : keys) {
                        int y = 95 + (repeat & 1);
                        for (LightLayer layer : LightLayer.values()) {
                            int before = world.getSavedLightValue(layer, x, y, z);
                            world.setLightValue(layer, x, y, z, before == 0 ? 11 : 0);
                            engine.scheduleLightingUpdate(layer, x - 2, y - 2, z - 2, x + 2, y + 2, z + 2);
                            while (engine.updatingLighting())
                                if (System.nanoTime() > deadline) throw new AssertionError("light timeout");
                            if (world.getSavedLightValue(layer, x, y, z) != before || engine.pendingUpdates() != 0)
                                throw new AssertionError("unsettled light");
                        }
                    }
            int rebuilds = 0;
            while (!dirty.isEmpty()) {
                if (++rebuilds > 4096 || System.nanoTime() > deadline) throw new AssertionError("dirty mesh timeout");
                minecraft.renderGlobal.updateDirtyChunks(minecraft.activeCamera);
            }
            GL41.glFinish();
            long elapsed = System.nanoTime() - start;
            if (rebuilds == 0 || world.getLightingEngine().pendingUpdates() != 0 || engine.pendingUpdates() != 0)
                throw new AssertionError("missing work or light left over");
            for (LightLayer layer : LightLayer.values())
                for (int x = -30; x < 30; x++)
                    for (int z = -30; z < 30; z++)
                        for (int y = 80; y < 112; y++) hash.update((byte) world.getSavedLightValue(layer, x, y, z));
            System.out.println("LIGHTWORK " + pass + " " + elapsed + " "
                    + HexFormat.of().formatHex(hash.digest()) + " rebuildPasses=" + rebuilds);
        }
    }

    private static void isolatePages(World world) throws Exception {
        if (!world.getLightingEngine().getClass().getName().equals("dev.kxnar.bta.lighting.LiveLightingEngine")
                || Boolean.getBoolean("btaopt.disable.sharedLight")
                || Boolean.getBoolean("btaopt.disable.LightStorageMixin")) return;
        var chunk = new Chunk(world, 0, 0);
        var accept = Class.forName("dev.kxnar.bta.lighting.SharedLightPages").getMethod("share", chunk.getClass());
        for (int fill : new int[] {0, 240}) {
            for (int i = 0; i < 4; i++) Arrays.fill(chunk.getSection(i).lightData = new byte[4096], (byte) fill);
            accept.invoke(null, chunk);
            var shared = chunk.getSection(0).lightData;
            for (int i = 1; i < 4; i++)
                if (chunk.getSection(i).lightData != shared) throw new AssertionError("no page sharing");
            chunk.getSection(1).setBrightness(LightLayer.Block, 0, 0, 0, 11);
            var packet = new byte[4100];
            packet[2] = 1;
            packet[3] = 42;
            chunk.getSection(2).setChunkSectionData(packet, 0, 0, 0, 16, 16, 16, 0);
            chunk.getSection(3).setChunkSectionData(packet, 0, 0, 0, 1, 1, 1, 0);
            if ((chunk.getSection(1).lightData[0] & 255) != (fill | 11)
                    || chunk.getSection(2).lightData[0] != 42
                    || chunk.getSection(3).lightData[0] != 42
                    || chunk.getSection(2).lightData == chunk.getSection(3).lightData)
                throw new AssertionError("lost section write");
            for (byte value : shared) if ((value & 255) != fill) throw new AssertionError("changed shared light");
        }
        System.out.println("AUDIT isolated light page writes=6");
    }

    static void verify(Minecraft minecraft) throws Exception {
        isolatePages(minecraft.currentWorld);
        Checks trace = new Checks();
        var out = trace.data;
        World world = minecraft.currentWorld;
        var engine = engine(world);
        var step = engine.getClass() == LightingEngineLegacy.class
                ? null
                : engine.getClass().getMethod("stepOne");
        List<?> boxes = (List<?>) Scenario.field(engine, "lightingToUpdate");
        var type = Class.forName("net.minecraft.core.world.lighting.LightingEngineLegacy$LightUpdate");
        var apply = type.getDeclaredMethod("performLightUpdate", LightingEngine.class, World.class);
        apply.setAccessible(true);
        var bounds = new Field[6];
        String[] names = {"minX", "minY", "minZ", "maxX", "maxY", "maxZ"};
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
            engine.scheduleLightingUpdate(layer, x - 2, 93, z - 2, x + 2, 97, z + 2);
            while (!boxes.isEmpty()) {
                if (++steps > 50000) throw new AssertionError("light did not settle");
                Object box = boxes.get(boxes.size() - 1);
                for (var field : bounds) out.writeInt(field.getInt(box));
                if (step == null) apply.invoke(boxes.remove(boxes.size() - 1), engine, world);
                else step.invoke(engine);
                out.writeInt(boxes.size());
                for (int dx = -1; dx <= 1; dx++)
                    for (int dz = 0; dz <= 1; dz++) out.writeByte(world.getSavedLightValue(layer, x + dx, 95, z + dz));
            }
            for (int dx = -12; dx <= 12; dx++)
                for (int dz = -12; dz <= 12; dz++)
                    for (int y = 83; y <= 107; y++) out.writeByte(world.getSavedLightValue(layer, x + dx, y, z + dz));
            if (world.getSavedLightValue(layer, x, 95, z) != original) throw new AssertionError("light residue");
        }
        trace.report("propagation-" + steps);
    }
}
