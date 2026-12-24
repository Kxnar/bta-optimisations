package fixture;

import java.lang.management.ManagementFactory;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScreenMainMenu;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.ChunkPos;
import org.lwjgl.opengl.GL41;

/** Observer for real menu and terrain swaps. Never drives rendering or loads a chunk. */
public final class Lifecycle {
    public static final boolean ENABLED = Boolean.getBoolean("fixture.lifecycle");
    private static boolean menu, started, terrain;
    private static long begin, first, near;

    public interface Section {
        boolean ready(int x, int y, int z);
    }

    private static net.minecraft.client.render.terrain.ChunkRenderer[] renderers;
    private static int width, height, depth;
    private static int frames, holes, empty, unbuilt, afterQuit;
    private static Map<?, ?> loaded;
    private static final ChunkPos probe = new ChunkPos();
    public static volatile long lastWrite;

    public static void menu(Object screen) {
        if (screen instanceof ScreenMainMenu) menu = true;
    }

    public static void draw() {
        if (QuitTrial.leaving()) afterQuit++;
        terrain = true;
    }

    static void verifyQuit() {
        if (afterQuit != 0) throw new AssertionError("world draw after quit input");
    }

    public static void start() {
        begin = System.nanoTime();
    }

    public static void entered(Minecraft mc) throws Exception {
        loaded = (Map<?, ?>) Scenario.field(mc.currentWorld.getChunkProvider(), "loadedChunks");
        renderers =
                (net.minecraft.client.render.terrain.ChunkRenderer[]) Scenario.field(mc.renderGlobal, "chunkRenderers");
        width = (int) Scenario.field(mc.renderGlobal, "xChunks");
        height = (int) Scenario.field(mc.renderGlobal, "yChunks");
        depth = (int) Scenario.field(mc.renderGlobal, "zChunks");
    }

    public static void swap() {
        if (!started) {
            if (!menu) return;
            started = true;
            GL41.glFinish();
            System.out.println(
                    "LIFE title_ms=" + ManagementFactory.getRuntimeMXBean().getUptime());
            Scenario.step();
            return;
        }
        if (loaded == null) return;
        var mc = Minecraft.getMinecraft();
        var p = mc.thePlayer;
        int x = (int) Math.floor(p.x) >> 4, z = (int) Math.floor(p.z) >> 4;
        int count = 0;
        synchronized (loaded) {
            for (int i = x - 1; i <= x + 1; i++)
                for (int j = z - 1; j <= z + 1; j++)
                    if (loaded.get(probe.set(i, j)) instanceof Chunk c
                            && c.world == mc.currentWorld
                            && c.isAtLocation(i, j)) count++;
        }
        // Same periodic slot mapping as RenderGlobal.setDirty. Require the actual
        // origin and a completed build, including correctly empty sections.
        int y = Math.max(0, Math.min(height - 1, ((int) Math.floor(p.y - 1)) >> 4));
        int built = 0;
        for (int i = x - 1; i <= x + 1; i++)
            for (int j = z - 1; j <= z + 1; j++) {
                int index = (Math.floorMod(j, depth) * height + y) * width + Math.floorMod(i, width);
                if (((Section) renderers[index]).ready(i, y, j)) built++;
            }
        if (built < 9) unbuilt++;
        frames++;
        if (count != 9) holes++;
        if (!terrain) empty++;
        if (terrain && mc.currentScreen == null && p.isAlive() && count == 9) {
            if (first == 0) {
                GL41.glFinish();
                first = System.nanoTime() - begin;
            }
            if (near == 0 && built == 9 && mc.currentWorld.getLightingEngine().pendingUpdates() == 0)
                near = System.nanoTime() - begin;
        }
        terrain = false;
    }

    static void finish() {
        if (first == 0 || near == 0) throw new AssertionError("missing terrain or near coverage");
        System.out.println("LIFE first_ns=" + first + " near_ns=" + near + " settle_ns=" + (System.nanoTime() - begin)
                + " swaps=" + frames + " missing_3x3=" + holes + " no_draw=" + empty + " incomplete_mesh=" + unbuilt);
        loaded = null;
        renderers = null;
    }
}
