package bench;

import static bench.Bench.game;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * Takes two pictures of each of several views, one in our way and one as close to BTA's as possible, and counts the
 * pixels that differ. Time stands still meanwhile. See PictureComparison in the mod for what the two ways are.
 */
final class PicturePairs extends Step {
    /** Above or below {@link Camera#y}, and the pitch: down, below the ground, up, and from high above. */
    private static final double[][] VIEWS = {{0, 20}, {-16, 5}, {0, -35}, {90, 15}};

    /** Out of 255. */
    private static final int VISIBLE = 8;

    private static final double SECONDS_TO_CALM_DOWN = 1.2, SECONDS_PER_PICTURE = 0.3;
    private static final double SECONDS_PER_PAIR = SECONDS_TO_CALM_DOWN + 3 * SECONDS_PER_PICTURE;

    /** A slow frame counts as this long, or it would skip a picture, and all pairs after it would show different views. */
    private static final double LONGEST_FRAME = 0.05;

    private double clock, lastSeconds;

    private final List<File> pictures = new ArrayList<>();
    private boolean isTaking;

    @Override
    boolean frame(long now, double seconds) throws Exception {
        clock += Math.min(seconds - lastSeconds, LONGEST_FRAME);
        lastSeconds = seconds;
        int pair = (int) (clock / SECONDS_PER_PAIR);
        if (pair == Options.PICTURE_PAIRS) {
            for (int i = 0; i < pair; i++) compare(i, pictures.get(2 * i), pictures.get(2 * i + 1));
            return true;
        }
        double[] view = VIEWS[pair % VIEWS.length];
        Camera.put(Camera.x, Camera.y + view[0], Camera.z, pair * 360. / Options.PICTURE_PAIRS, view[1]);
        game.thePlayer.setNoclip(true);
        // Also in the picture, and it would say how the last one is called.
        game.hudIngame.clearChatMessages();

        double inPair = clock - pair * SECONDS_PER_PAIR;
        // The view first has to stop bobbing.
        game.timer.fps = inPair < 0.5 ? 1 : 0;
        // Our way, its picture, BTA's way, its picture.
        double inPictures = inPair - SECONDS_TO_CALM_DOWN;
        System.setProperty("btaopt.passes", String.valueOf(inPictures >= SECONDS_PER_PICTURE));
        boolean isDue = inPictures >= 0 && inPictures < SECONDS_PER_PICTURE || inPictures >= 2 * SECONDS_PER_PICTURE;
        if (isDue && !isTaking) Pictures.take(pictures::add);
        isTaking = isDue;
        return false;
    }

    private static void compare(int pair, File ours, File plain) throws IOException {
        BufferedImage a = ImageIO.read(ours), b = ImageIO.read(plain);
        int differing = 0, visible = 0;
        for (int y = 0; y < a.getHeight(); y++)
            for (int x = 0; x < a.getWidth(); x++) {
                int difference = difference(a.getRGB(x, y), b.getRGB(x, y));
                if (difference > 0) differing++;
                if (difference >= VISIBLE) visible++;
            }
        System.out.println("BENCH pair " + pair + " differing=" + differing + " visible=" + visible + " of="
                + a.getWidth() * a.getHeight() + " " + ours.getName() + " " + plain.getName());
    }

    /** Of red, green or blue, whichever differs most. */
    private static int difference(int a, int b) {
        int most = 0;
        for (int shift = 0; shift < 24; shift += 8)
            most = Math.max(most, Math.abs((a >> shift & 255) - (b >> shift & 255)));
        return most;
    }
}
