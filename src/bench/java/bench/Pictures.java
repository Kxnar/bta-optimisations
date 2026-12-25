package bench;

import java.io.File;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.util.helper.ScreenShot;

/** Takes screenshots in the way that the game's own key does. */
public final class Pictures {
    private Pictures() {}

    /** Who wants to know the file of the next picture. Null if there is none to take. */
    private static Consumer<File> next;

    /** Takes a picture of this frame once it is complete, if pictures were asked for. */
    static void take() {
        if (Options.PICTURES) take(file -> {});
    }

    /** Always takes a picture, and says which file it will be in. */
    static void take(Consumer<File> receiver) {
        next = receiver;
    }

    /** Called by the mixin once a frame has been drawn. */
    public static void drawn() {
        if (next == null) return;
        var game = Minecraft.getMinecraft();
        var window = game.gameWindow;
        ScreenShot.saveScreenshot(game, game.getMinecraftDir(), window.getWidthPixels(), window.getHeightPixels());
        next.accept(lastFile());
        next = null;
    }

    /** The game writes it a few frames later. */
    private static File lastFile() {
        try {
            var file = ScreenShot.class.getDeclaredField("destFile");
            file.setAccessible(true);
            return (File) file.get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
