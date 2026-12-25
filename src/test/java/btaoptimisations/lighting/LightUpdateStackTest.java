package btaoptimisations.lighting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.lighting.LightingEngineLegacy;
import org.junit.jupiter.api.Test;

/** The packed stack of light updates, against a plain list. BTA's box class can only be seen by subclasses. */
class LightUpdateStackTest extends LightingEngineLegacy {
    LightUpdateStackTest() {
        super(null);
    }

    @Test
    void packedPositionsComeBack() {
        Random random = new Random(8123);
        for (int i = 0; i < 20000; i++) {
            int x = random.nextInt(64000001) - 32000000, z = random.nextInt(64000001) - 32000000;
            int y = random.nextInt(2048) - 1024;
            long packed = LightUpdateStack.pack(x, y, z);
            assertEquals(x, LightUpdateStack.x(packed));
            assertEquals(y, LightUpdateStack.y(packed));
            assertEquals(z, LightUpdateStack.z(packed));
        }
    }

    @Test
    void keepsBoxesThatChangeWhileTheyAreAmongTheNewest() {
        Random random = new Random(8123);
        var stack = new LightUpdateStack.Stack();
        List<LightUpdate> plain = new ArrayList<>();
        for (int i = 0; i < 20000; i++) {
            int x = random.nextInt(64000001) - 32000000, z = random.nextInt(64000001) - 32000000;
            int y = random.nextInt(2048) - 1024;
            // Too far away to be packed.
            if (i % 37 == 0) x = Integer.MIN_VALUE;
            LightLayer layer = random.nextBoolean() ? LightLayer.Sky : LightLayer.Block;
            plain.add(new LightUpdate(layer, x, y, z, x + 3, y + 1, z + 1));
            stack.add(new LightUpdate(layer, x, y, z, x + 3, y + 1, z + 1));
            int recent = i - random.nextInt(Math.min(i + 1, LightUpdateStack.MERGE_WINDOW));
            stack.get(recent).maxY++;
            plain.get(recent).maxY++;
        }
        stack.subList(0, 9017).clear();
        plain.subList(0, 9017).clear();
        while (!stack.isEmpty()) {
            int last = stack.size() - 1;
            assertEquals(describe(plain.remove(last)), describe(stack.remove(last)));
        }
        assertTrue(plain.isEmpty());
    }

    private static String describe(LightUpdate box) {
        return box.layer + " " + box.minX + " " + box.minY + " " + box.minZ + " to " + box.maxX + " " + box.maxY + " "
                + box.maxZ;
    }
}
