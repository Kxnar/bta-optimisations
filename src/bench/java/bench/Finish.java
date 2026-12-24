package bench;

import static bench.Bench.game;

/** Writes down what was asked for about the end, and closes the game. */
final class Finish extends Step {
    @Override
    void begin() throws Exception {
        if (Options.SWING) WorldLists.check(game.currentWorld);
        var java = Runtime.getRuntime();
        System.out.printf(
                "BENCH heap used=%d committed=%d%n",
                java.totalMemory() - java.freeMemory() >> 20, java.totalMemory() >> 20);
        if (!Options.DUMP.isEmpty()) WorldDump.write(Options.DUMP);
        System.out.println("BENCH complete");
        game.shutdown();
    }

    @Override
    boolean frame(long now, double seconds) {
        return true;
    }
}
