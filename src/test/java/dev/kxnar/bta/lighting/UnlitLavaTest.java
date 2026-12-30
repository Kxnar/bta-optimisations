package dev.kxnar.bta.lighting;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Random;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.lighting.LightingEngineLegacy;
import org.junit.jupiter.api.Test;

/**
 * Lava that stays dark, against BTA's own boxes and against light spread the slow way. BTA's box class can only be
 * seen by subclasses.
 */
class UnlitLavaTest extends LightingEngineLegacy {
    UnlitLavaTest() {
        super(null);
    }

    @Test
    void mergesBoxesLikeBta() {
        var random = new Random(5150);
        var ours = new UnlitLava.Updates();
        int grown = 0;
        for (int i = 0; i < 300_000; i++) {
            int lowX = random.nextInt(9) - 4, lowY = random.nextInt(9) - 4, lowZ = random.nextInt(9) - 4;
            int highX = lowX + random.nextInt(4), highY = lowY + random.nextInt(4), highZ = lowZ + random.nextInt(4);
            int x = lowX + random.nextInt(8) - 3, y = lowY + random.nextInt(8) - 3, z = lowZ + random.nextInt(8) - 3;
            int endX = x + random.nextInt(2), endY = y + random.nextInt(2), endZ = z + random.nextInt(2);
            var real = new LightUpdate(LightLayer.Block, lowX, lowY, lowZ, highX, highY, highZ);
            ours.clear();
            ours.add(false, lowX, lowY, lowZ, highX, highY, highZ);
            boolean joined = real.expandToContain(x, y, z, endX, endY, endZ);
            ours.add(false, x, y, z, endX, endY, endZ);
            assertEquals(joined ? 1 : 2, ours.count);
            assertEquals(Math.min(lowY, y), ours.lowestBlockY);
            assertArrayEquals(
                    new int[] {real.minX, real.minY, real.minZ, real.maxX, real.maxY, real.maxZ},
                    new int[] {ours.lowX[0], ours.lowY[0], ours.lowZ[0], ours.highX[0], ours.highY[0], ours.highZ[0]});
            if (joined) grown++;
        }
        assertTrue(grown > 5_000 && grown < 270_000, "" + grown);
    }

    @Test
    void respectsLayerAndTwelveUpdateWindowAcrossGrowth() {
        var updates = new UnlitLava.Updates();
        for (int i = 0; i < 1100; i++) updates.add(true, i * 4, 5, 3, i * 4, 5, 3);
        assertEquals(Integer.MAX_VALUE, updates.lowestBlockY);
        int inside = (1100 - 12) * 4;
        updates.add(true, inside, 5, 3, inside, 5, 3);
        assertEquals(1100, updates.count);
        updates.add(true, inside - 4, 5, 3, inside - 4, 5, 3);
        assertEquals(1101, updates.count);
        updates.add(false, inside - 4, 5, 3, inside - 4, 5, 3);
        assertEquals(1102, updates.count);
        assertEquals(5, updates.lowestBlockY);
        updates.clear();
        assertEquals(0, updates.count);
        assertEquals(Integer.MAX_VALUE, updates.lowestBlockY);
    }

    private static final int SIDE = 48, LAYER = SIDE * SIDE, HIGH = 20;
    private static final int AIR = 0, STONE = 1, LAVA = 2, LAMP = 3, MIST = 4;

    @Test
    void findsTheLavaThatStaysDark() {
        var random = new Random(5150);
        var solver = new ColumnLightSolver();
        var loss = new byte[0x4000];
        var glow = new byte[0x4000];
        Arrays.fill(loss, (byte) 1);
        loss[STONE] = loss[LAVA] = 15;
        loss[MIST] = 3;
        glow[LAVA] = 15;
        glow[LAMP] = 5;
        solver.lossById = loss;
        solver.emissionById = glow;
        var lava = new LavaLighting(solver);
        long[] cold = new long[258 * SIDE], hot = new long[258 * SIDE];
        lava.unlitRows = cold;
        lava.litRows = hot;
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
            var blocks = solver.blocks;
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
            lava.lightUp(top);
            slow(ids, dark, loss, glow);
            for (int c = 0; c < ids.length; c++)
                if (ids[c] == LAVA) {
                    int row = (c / LAYER + 1) * SIDE + c / SIDE % SIDE;
                    assertTrue((cold[row] >>> c % SIDE & 1) != 0 == dark.get(c), "round " + round + " at " + c);
                    assertTrue((hot[row] >>> c % SIDE & 1) != 0 != dark.get(c));
                }
            for (byte left : solver.level) assertTrue(left == 0);
            stayed += dark.cardinality();
            woken += before - dark.cardinality();
        }
        assertTrue(stayed > 1000 && woken > 1000, stayed + " " + woken);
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
}
