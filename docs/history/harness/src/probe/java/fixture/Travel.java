package fixture;

import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.core.world.pos.ChunkPos;

/** Stream four partly overlapping views and return to the origin. */
final class Travel {
    static final boolean ENABLED = Boolean.getBoolean("fixture.travel");
    private static final int[][] CENTRES = {{0, 0}, {-3, 0}, {-3, 3}, {0, 3}, {0, 0}};
    private static int stop;

    static boolean full(Object provider) throws Exception {
        Map<?, ?> loaded = (Map<?, ?>) Scenario.field(provider, "loadedChunks");
        synchronized (loaded) {
            return loaded.size() == 121;
        }
    }

    static boolean advance(Minecraft minecraft, Object provider, int frame, long now) throws Exception {
        Map<?, ?> loaded = (Map<?, ?>) Scenario.field(provider, "loadedChunks");
        int cx = CENTRES[stop][0], cz = CENTRES[stop][1];
        synchronized (loaded) {
            if (loaded.size() != 121) throw new AssertionError("incomplete coverage");
            for (int dx = -5; dx <= 5; dx++)
                for (int dz = -5; dz <= 5; dz++)
                    if (!loaded.containsKey(new ChunkPos(cx + dx, cz + dz)))
                        throw new AssertionError("resident mismatch");
        }
        var player = minecraft.thePlayer;
        if (!player.isAlive() || ((int) player.x >> 4) != cx || ((int) player.z >> 4) != cz)
            throw new AssertionError("player left route");
        System.out.println("TRAVEL stop=" + stop + " x=" + cx + " z=" + cz + " frame=" + frame + " ns=" + now
                + " ticks=" + minecraft.ticksRan);
        if (++stop == CENTRES.length) return false;
        int x = CENTRES[stop][0] * 16 + 8, z = CENTRES[stop][1] * 16 + 8;
        int y = minecraft.currentWorld.getHeightValue(x, z);
        player.xd = player.yd = player.zd = 0;
        player.moveTo(x + 0.5, y, z + 0.5, 90 * stop, 20);
        minecraft.renderGlobal.resortChunks(x, y, z);
        return true;
    }
}
