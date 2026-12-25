package dev.kxnar.bta.site;

import dev.kxnar.bta.lighting.ColumnLightSolver;
import dev.kxnar.bta.lighting.UnlitLava;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Random;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.World;
import net.minecraft.core.world.lighting.LightingEngineLegacy;

/** Dark lava against BTA's own boxes, and against light spread the slow way. */
public abstract class EmbersTests extends LightingEngineLegacy {
    private EmbersTests(World world) {
        super(world);
    }

    public static void run() throws Exception {
        var random = new Random(5150);
        int grown = 0;
        for (int i = 0; i < 300_000; i++) {
            int[] b = new int[7];
            for (int k = 1; k < 4; k++) {
                b[k] = random.nextInt(9) - 4;
                b[k + 3] = b[k] + random.nextInt(4);
            }
            int x = b[1] + random.nextInt(8) - 3, y = b[2] + random.nextInt(8) - 3, z = b[3] + random.nextInt(8) - 3;
            int x1 = x + random.nextInt(2), y1 = y + random.nextInt(2), z1 = z + random.nextInt(2);
            var real = new LightUpdate(LightLayer.Block, b[1], b[2], b[3], b[4], b[5], b[6]);
            boolean joined = real.expandToContain(x, y, z, x1, y1, z1);
            assert UnlitLava.grow(b, 1, x, y, z, x1, y1, z1) == joined;
            assert Arrays.equals(b, new int[] {0, real.minX, real.minY, real.minZ, real.maxX, real.maxY, real.maxZ});
            if (joined) grown++;
        }
        assert grown > 5_000 && grown < 270_000 : grown;
        lakes(random);
        System.out.println("Light boxes and dark lava passed");
    }

    private static final int SIDE = 48, LAYER = SIDE * SIDE, HIGH = 20;
    private static final int AIR = 0, STONE = 1, LAVA = 2, LAMP = 3, MIST = 4;

    private static void lakes(Random random) throws Exception {
        var flood = new ColumnLightSolver();
        var loss = new byte[0x4000];
        var glow = new byte[0x4000];
        Arrays.fill(loss, (byte) 1);
        loss[STONE] = loss[LAVA] = 15;
        loss[MIST] = 3;
        glow[LAVA] = 15;
        glow[LAMP] = 5;
        set(flood, "loss", loss);
        set(flood, "glow", glow);
        long[] cold = new long[258 * SIDE], hot = new long[258 * SIDE];
        set(flood, "cold", cold);
        set(flood, "hot", hot);
        var kindle = ColumnLightSolver.class.getDeclaredMethod("kindle", int.class);
        kindle.setAccessible(true);
        int stayed = 0, woken = 0;
        for (int round = 0; round < 40; round++) {
            var ids = new short[HIGH * LAYER];
            var dark = new BitSet();
            float open = .1f + random.nextFloat() * .45f, seeds = round % 4 == 0 ? 0 : .01f * random.nextFloat();
            Arrays.fill(cold, 0);
            Arrays.fill(hot, 0);
            int top = -1;
            // Lava lies in the lower half, and has air, stone and lamps around it.
            for (int c = 0; c < ids.length; c++) {
                int y = c / LAYER, x = c % SIDE, row = (y + 1) * SIDE + c / SIDE % SIDE;
                float r = random.nextFloat();
                ids[c] = (short)
                        (r < open
                                ? AIR
                                : r < open + .02f
                                        ? MIST
                                        : r < open + .0203f ? LAMP : y < HIGH / 2 && r > .93f ? LAVA : STONE);
                if (glow[ids[c]] == 0) continue;
                if (ids[c] == LAVA && random.nextFloat() >= seeds) {
                    dark.set(c);
                    top = y;
                    cold[row] |= 1L << x;
                } else hot[row] |= 1L << x;
            }
            var blocks = (short[][]) get(flood, "blocks");
            for (int i = 0; i < blocks.length; i++) {
                blocks[i] = new short[4096];
                for (int k = 0; k < 4096; k++) {
                    int c = ((i / 9 << 4) + (k >> 8)) * LAYER
                            + (i % 9 / 3 * 16 + (k >> 4 & 15)) * SIDE
                            + i % 3 * 16
                            + (k & 15);
                    blocks[i][k] = c < ids.length ? ids[c] : (short) STONE;
                }
            }
            int before = dark.cardinality();
            kindle.invoke(flood, top);
            slow(ids, dark, loss, glow);
            for (int c = 0; c < ids.length; c++)
                if (ids[c] == LAVA) {
                    int row = (c / LAYER + 1) * SIDE + c / SIDE % SIDE;
                    assert (cold[row] >>> c % SIDE & 1) != 0 == dark.get(c) : "round " + round + " at " + c;
                    assert (hot[row] >>> c % SIDE & 1) != 0 != dark.get(c);
                }
            for (byte left : (byte[]) get(flood, "level")) assert left == 0;
            stayed += dark.cardinality();
            woken += before - dark.cardinality();
        }
        assert stayed > 1000 && woken > 1000 : stayed + " " + woken;
    }

    /** Spreads light one block at a time until nothing changes, and lights lava as soon as light is next to it. */
    private static void slow(short[] ids, BitSet dark, byte[] loss, byte[] glow) {
        var level = new byte[ids.length];
        for (boolean again = true; again; ) {
            again = false;
            for (int c = 0; c < ids.length; c++) {
                int x = c % SIDE, z = c / SIDE % SIDE, y = c / LAYER, most = 0;
                if (x > 0) most = Math.max(most, level[c - 1]);
                if (x < SIDE - 1) most = Math.max(most, level[c + 1]);
                if (z > 0) most = Math.max(most, level[c - SIDE]);
                if (z < SIDE - 1) most = Math.max(most, level[c + SIDE]);
                if (y > 0) most = Math.max(most, level[c - LAYER]);
                if (y < HIGH - 1) most = Math.max(most, level[c + LAYER]);
                if (most > 0) dark.clear(c);
                int value = Math.max(most - loss[ids[c]], dark.get(c) ? 0 : glow[ids[c]]);
                if (value <= level[c]) continue;
                level[c] = (byte) value;
                again = true;
            }
        }
    }

    private static void set(Object of, String name, Object value) throws Exception {
        var f = of.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(of, value);
    }

    private static Object get(Object of, String name) throws Exception {
        var f = of.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(of);
    }
}
