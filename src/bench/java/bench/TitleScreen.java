package bench;

import static bench.Bench.game;

import java.lang.management.ManagementFactory;
import net.minecraft.client.gui.ScreenMainMenu;
import net.minecraft.client.render.OpenGLHelper;

/** Waits for the title screen, and then as long as a person would at least. */
final class TitleScreen extends Step {
    private long since;
    private boolean hasPicture;

    @Override
    boolean frame(long now, double seconds) {
        if (!(game.currentScreen instanceof ScreenMainMenu)) return false;
        if (since == 0) {
            since = now;
            printClient();
            System.out.println(
                    "BENCH title ms=" + ManagementFactory.getRuntimeMXBean().getUptime());
            if (Options.TEXTURES) Textures.print(game);
        }
        if (Options.TOUR && !hasPicture && now - since >= Options.TITLE / 2) {
            hasPicture = true;
            Pictures.take();
        }
        return now - since >= Options.TITLE;
    }

    static void printClient() {
        System.out.println("BENCH display " + game.gameWindow.getWidthPixels() + "x" + game.gameWindow.getHeightPixels()
                + " renderer=" + OpenGLHelper.renderer);
    }
}
