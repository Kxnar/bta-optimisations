package bench;

import static bench.Bench.game;

import java.util.List;
import java.util.concurrent.Callable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Screen;
import net.minecraft.client.gui.ScreenPause;
import net.minecraft.client.gui.ScreenPhotoMode;
import net.minecraft.client.gui.chat.ScreenChat;
import net.minecraft.client.gui.guidebook.ScreenGuidebook;
import net.minecraft.client.gui.options.ScreenOptions;
import net.minecraft.client.option.GameSettings;

/** Opens the most common menus one after the other and takes a picture of each. */
final class MenuTour extends Step {
    private static final double SECONDS_UNTIL_PICTURE = 0.9, SECONDS_AFTER_PICTURE = 0.3;
    private static final int DEBUG_SCREEN = 1;

    private static final List<Callable<Screen>> STOPS = List.of(
            () -> null,
            () -> null, // with the debug screen
            ScreenPause::new,
            () -> new ScreenOptions(null),
            MenuTour::inventory,
            ScreenChat::new,
            () -> new ScreenGuidebook(null),
            ScreenPhotoMode::new,
            () -> null);

    private int stop = -1;
    /** When this stop began, and when its picture was taken. */
    private double stopStart, pictureTime = Double.NEGATIVE_INFINITY;

    private int pictures;

    private static Screen inventory() throws ReflectiveOperationException {
        var screen = Minecraft.class.getDeclaredMethod("getInventoryScreen");
        screen.setAccessible(true);
        return (Screen) screen.invoke(game);
    }

    @Override
    boolean frame(long now, double seconds) throws Exception {
        Camera.look(45, 20);
        game.thePlayer.setNoclip(true);
        boolean hasPicture = pictures > stop;
        if (hasPicture && seconds - pictureTime > SECONDS_AFTER_PICTURE) {
            stop++;
            stopStart = seconds;
            GameSettings.SHOW_DEBUG_SCREEN.value = stop == DEBUG_SCREEN;
            game.displayScreen(stop < STOPS.size() ? STOPS.get(stop).call() : null);
            if (stop == STOPS.size()) {
                System.out.println("BENCH tour pictures=" + pictures);
                return true;
            }
        }
        if (pictures == stop && seconds - stopStart > SECONDS_UNTIL_PICTURE) {
            pictures++;
            pictureTime = seconds;
            Pictures.take();
        }
        return false;
    }
}
