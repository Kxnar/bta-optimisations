package bench;

import static bench.Bench.game;

import net.minecraft.core.world.pos.ChunkPos;

/** A loading-screen block lookup after the player has moved, before the old world has saved. */
public final class PortalReturn extends Step {
    private static Object sourceArea;
    private static boolean checked;

    @Override
    void begin() throws Exception {
        if (game.currentWorld.dimension.id != 1) throw new AssertionError("Expected the Nether");
        sourceArea = area();
        game.usePortal(0, null);
        if (!checked || game.currentWorld.dimension.id != 0) throw new AssertionError("Missed portal return");
        game.displayScreen(null);
        Camera.startHere();
        Camera.x += 8;
        Camera.look(0, 20);
        System.out.println("BENCH portal returned");
    }

    public static void checkSource() throws ReflectiveOperationException {
        if (sourceArea == null) return;
        var provider = game.currentWorld.getChunkProvider();
        var target = new ChunkPos(game.thePlayer);
        provider.setCurrentChunkOver(target);
        provider.provideChunk(target, true);
        if (!provider.isChunkLoaded(target)) throw new AssertionError("Portal block lookup failed");
        if (!sourceArea.equals(area()))
            throw new AssertionError("Source view moved during portal travel: " + sourceArea + " -> " + area());
        sourceArea = null;
        checked = true;
    }

    private static Object area() throws ReflectiveOperationException {
        var provider = game.currentWorld.getChunkProvider();
        var field = provider.getClass().getDeclaredField("area");
        field.setAccessible(true);
        return field.get(provider);
    }

    @Override
    boolean frame(long now, double seconds) {
        return true;
    }
}
