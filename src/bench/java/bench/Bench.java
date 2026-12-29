package bench;

import java.util.ArrayDeque;
import java.util.Queue;
import net.minecraft.client.Minecraft;

/**
 * Plays the game by itself and measures it, by the clock on the wall: every client flies the same distance in the same
 * seconds, so a fast one cannot make its work smaller. Results go to the log in lines that begin with BENCH, where
 * tools/bench.py finds them.
 *
 * <p>A run is a list of {@link Step}s, one after the other.
 */
public final class Bench {
    private Bench() {}

    private static final Queue<Step> plan = plan();
    static Minecraft game;

    private static Step step;
    /** How many steps have begun. */
    private static int number;
    /** The game draws a few frames by itself while a world opens or closes. They do not count. */
    private static boolean isInFrame;

    private static boolean isOver;

    private static Queue<Step> plan() {
        var plan = new ArrayDeque<Step>();
        plan.add(new TitleScreen());
        plan.add(new OpeningWorld());
        plan.add(new Loading());
        if (Options.PORTAL_RETURN) {
            plan.add(new PortalReturn());
            plan.add(new Loading());
        }
        if (Options.FURNACES > 0) plan.add(new Furnaces());
        if (Options.TOUR) plan.add(new MenuTour());
        else if (Options.PICTURE_PAIRS > 0) plan.add(new PicturePairs());
        else {
            if (Options.STANDING > 0) plan.add(new Standing());
            if (Options.FLYING > 0) plan.add(new Flying());
            if (Options.GLIDING > 0) {
                plan.add(new Gliding.Start());
                plan.add(new Gliding());
            }
            for (int i = 1; i <= Options.JUMPS; i++) plan.add(new Jump(i));
        }
        for (int i = Options.REOPEN; i > 0; i--) {
            plan.add(new Pause());
            if (Options.HURRY) plan.add(new HurryAway());
            plan.add(new LeavingWorld(i));
            plan.add(new ReturningToWorld());
        }
        plan.add(new Pause());
        plan.add(new Finish());
        return plan;
    }

    /** Called by the mixin, at the start of every frame. */
    public static void frame() {
        game = Minecraft.getMinecraft();
        if (game == null) return;
        if (!Options.SCRIPT.isEmpty()) {
            Play.frame();
            return;
        }
        if (isInFrame || isOver) return;
        isInFrame = true;
        try {
            advance();
        } catch (Throwable thrown) {
            thrown.printStackTrace();
            System.out.println("BENCH failed " + thrown);
            Runtime.getRuntime().halt(1);
        }
        isInFrame = false;
    }

    private static void advance() throws Exception {
        if (step == null) next();
        long now = System.nanoTime();
        Parts.frame(step.times.count());
        step.times.add(now);
        Sampler.frame(number, step.times.count(), now);
        if (game.currentWorld != null) game.currentWorld.setWorldTime(Options.TIME_OF_DAY);
        if (step.frame(now, step.times.seconds(now))) next();
    }

    private static void next() throws Exception {
        if (Options.HEAP && number > 0) Heap.print(step.getClass().getSimpleName());
        step = plan.poll();
        if (step == null) {
            isOver = true;
            return;
        }
        number++;
        step.begin();
        Parts.clear();
        Sampler.clear();
        step.times = new FrameTimes(number);
    }
}
