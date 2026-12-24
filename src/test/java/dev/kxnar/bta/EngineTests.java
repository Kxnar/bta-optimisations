package dev.kxnar.bta;

import dev.kxnar.bta.lighting.LightUpdateStack;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.World;
import net.minecraft.core.world.lighting.LightingEngineLegacy;

/** No live world or device. */
abstract class EngineTests extends LightingEngineLegacy {
    private EngineTests(World world) {
        super(world);
    }

    static void run() throws Exception {
        Random random = new Random(8123);
        var stack = new LightUpdateStack.Queue();
        List<LightUpdate> reference = new ArrayList<>();
        for (int i = 0; i < 20000; i++) {
            int x = random.nextInt(64000001) - 32000000, z = random.nextInt(64000001) - 32000000;
            int y = random.nextInt(2048) - 1024;
            long p = LightUpdateStack.pack(x, y, z);
            assert LightUpdateStack.x(p) == x && LightUpdateStack.y(p) == y && LightUpdateStack.z(p) == z;
            if (i % 37 == 0) x = Integer.MIN_VALUE;
            LightLayer layer = random.nextBoolean() ? LightLayer.Sky : LightLayer.Block;
            reference.add(new LightUpdate(layer, x, y, z, x + 3, y + 1, z + 1));
            stack.add(new LightUpdate(layer, x, y, z, x + 3, y + 1, z + 1));
            int j = i - random.nextInt(Math.min(i + 1, 12));
            stack.get(j).maxY++;
            reference.get(j).maxY++;
        }
        stack.subList(0, 9017).clear();
        reference.subList(0, 9017).clear();
        while (!stack.isEmpty()) {
            int i = stack.size() - 1;
            LightUpdate a = stack.remove(i), b = reference.remove(i);
            assert a.layer == b.layer
                    && a.minX == b.minX
                    && a.minY == b.minY
                    && a.minZ == b.minZ
                    && a.maxX == b.maxX
                    && a.maxY == b.maxY
                    && a.maxZ == b.maxZ;
        }
        System.out.println("Packed light order passed");
    }
}
