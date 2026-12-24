package bench;

import static bench.Bench.game;

import java.io.File;
import java.util.Locale;

/** Opens the world again that {@link LeavingWorld} left, and checks that everything is as it was. */
final class ReturningToWorld extends Step {
    private FullView view;

    @Override
    void begin() {
        String save = Options.SAVE;
        if (save.isEmpty()) save = new File(game.getMinecraftDir(), "saves").list()[0];
        long start = System.nanoTime();
        OpeningWorld.open(save);
        game.displayScreen(null);
        System.out.printf(Locale.ROOT, "BENCH reopen s=%.3f%n", (System.nanoTime() - start) / 1e9);
    }

    @Override
    boolean frame(long now, double seconds) throws Exception {
        if (view == null) view = new FullView("refill", times);
        Camera.lookFromAbove(45, 20);
        if (!view.isComplete(now)) return false;
        Reopen.compare(game.currentWorld);
        return true;
    }
}
