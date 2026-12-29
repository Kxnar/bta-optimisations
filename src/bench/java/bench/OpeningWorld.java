package bench;

import static bench.Bench.game;

import java.lang.reflect.Method;
import java.util.Locale;
import net.minecraft.client.player.controller.PlayerControllerSP;
import net.minecraft.core.player.gamemode.Gamemodes;
import net.minecraft.core.world.settings.WorldConfiguration;
import net.minecraft.core.world.type.WorldType;
import net.minecraft.core.world.type.WorldTypeGroups;
import net.minecraft.core.world.type.WorldTypes;

/** Makes a new world or opens the save, and waits until the loading screen is gone. */
final class OpeningWorld extends Step {
    /** Nobody sees what is drawn while this returns true. Null in clients without our mod. */
    private static final Method isLoadingScreenHeld = loadingScreenHold();

    private boolean wasHeld;

    private static Method loadingScreenHold() {
        try {
            return Class.forName("dev.kxnar.bta.pacing.LoadingScreenHold").getMethod("isHeld");
        } catch (ReflectiveOperationException notOurMod) {
            return null;
        }
    }

    @Override
    void begin() throws Exception {
        // This is what choosing another texture pack does.
        if (Options.RELOAD) game.texturePackList.refresh();
        long start = System.nanoTime();
        if (Options.SAVE.isEmpty()) game.createAndStartWorld(newWorld());
        else open(Options.SAVE);
        if (Options.DIMENSION != 0) game.usePortal(Options.DIMENSION, null);
        game.displayScreen(null);
        System.out.printf(Locale.ROOT, "BENCH open s=%.3f%n", (System.nanoTime() - start) / 1e9);
        Camera.startHere();
        if (Options.PORTAL_RETURN) {
            // Away from the arrival portal, with disjoint source and scaled destination views.
            Camera.x = 97.5;
            Camera.z = 262.5;
            Camera.look(0, 20);
        }
    }

    static void open(String save) {
        game.playerController = new PlayerControllerSP(game);
        game.startWorld(save);
    }

    private static WorldConfiguration newWorld() throws ReflectiveOperationException {
        var world = new WorldConfiguration();
        world.setWorldName("Bench");
        world.setGamemode(Gamemodes.CREATIVE);
        world.setNumericSeed(Options.SEED);
        world.getSpawnerConfig().setHostileSpawning(false);
        if (!Options.WORLD_TYPE.isEmpty()) {
            var type = (WorldType) WorldTypes.class.getField(Options.WORLD_TYPE).get(null);
            world.setWorldTypeGroup(new WorldTypeGroups.Group(type));
        }
        return world;
    }

    @Override
    boolean frame(long now, double seconds) throws Exception {
        boolean isHeld = isLoadingScreenHeld != null && (boolean) isLoadingScreenHeld.invoke(null);
        if (isHeld) {
            wasHeld = true;
            Camera.look(0, 20);
            return false;
        }
        if (wasHeld) System.out.printf(Locale.ROOT, "BENCH veil s=%.3f%n", seconds);
        return true;
    }
}
