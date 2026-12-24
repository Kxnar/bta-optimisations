package fixture;

import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.core.world.pos.ChunkPos;

/** Two fixed frame inputs inside the normal long window. Do not wait for a quiet frame between them. */
final class MovingReplay {
    static final boolean ENABLED = Boolean.getBoolean("fixture.movingReplay");

    private static void coverage(Minecraft minecraft, Object provider, int cx, int cz) throws Exception {
        var player = minecraft.thePlayer;
        if (!player.isAlive() || ((int) player.x >> 4) != cx || ((int) player.z >> 4) != cz)
            throw new AssertionError("left replay route");
        Map<?, ?> loaded = (Map<?, ?>) Scenario.field(provider, "loadedChunks");
        synchronized (loaded) {
            if (loaded.size() != 361) throw new AssertionError("incomplete replay coverage");
            for (int dx = -9; dx <= 9; dx++)
                for (int dz = -9; dz <= 9; dz++)
                    if (!loaded.containsKey(new ChunkPos(cx + dx, cz + dz)))
                        throw new AssertionError("missing replay column");
        }
    }

    static void step(Minecraft minecraft, Object provider, int elapsed) throws Exception {
        if (elapsed == 16384) {
            coverage(minecraft, provider, -3, 3);
            System.out.println("ROUTE covered=361 frame=16384");
            return;
        }
        if (elapsed != 512 && elapsed != 8192) return;
        coverage(minecraft, provider, elapsed == 512 ? 0 : -3, 0);
        int x = -40, z = elapsed == 512 ? 8 : 56;
        var player = minecraft.thePlayer;
        int y = minecraft.currentWorld.getHeightValue(x, z);
        player.xd = player.yd = player.zd = 0;
        player.moveTo(x + .5, y, z + .5, elapsed == 512 ? 90 : 180, 20);
        minecraft.renderGlobal.resortChunks(x, y, z);
        System.out.println("ROUTE covered=361 frame=" + elapsed);
    }
}
