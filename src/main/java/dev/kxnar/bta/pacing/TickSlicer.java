package dev.kxnar.bta.pacing;

import dev.kxnar.bta.world.ChunkStreamer;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.client.entity.player.PlayerLocal;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.util.debug.Debug;

/**
 * BTA does a whole tick within one frame, which then takes several times as long
 * as the others. Here only the start of a tick does, up to where the player has
 * moved. The rest is done a little at a time between the frames that follow.
 *
 * It is the same code in the same order: it runs on a thread of its own, but only
 * while the game thread stands still, and may stop between two entities, chunks or
 * the like. Whatever a tick still owes is done before the next one starts, and
 * before the world is saved or left. If there are few frames there are few stops.
 */
public final class TickSlicer {
    private TickSlicer() {}

    /** An entity knows which tick last moved it. */
    public interface Moved {
        int btaopt$moved();

        void btaopt$moved(int tick);
    }

    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.slices");
    /** How far into a tick its work should be done. */
    private static final double DONE = Double.parseDouble(System.getProperty("btaopt.slices.done", "0.85"));
    /** Less than this is not worth waking the other thread for. */
    private static final long LEAST = 150_000;
    /**
     * A slice takes no longer than this, or than half of a frame if frames are long. With a fixed limit a
     * long tick would not end before the next one is due when there are few frames.
     */
    private static final long FIRST_SLICE = 2_000_000, MAX_SLICE = 2_500_000, TAIL_SLICE = 3_000_000;
    /** While another tick waits, and for each that does. */
    private static final long NEXT_SLICE = 2_500_000,
            LATE_SLICE = 500_000,
            MOST_SLICE = 4_000_000,
            CATCH_SLICE = 6_000_000;

    private static final int GAME = 0, TICK = 1;
    private static Thread game, other;
    private static volatile int turn;
    // Everything below belongs to whoever has the turn.
    private static Runnable rest, errand;
    private static Throwable failure, refused;
    private static long until;
    private static boolean running, fresh, free;
    private static int tick;
    private static Object player;
    private static long last, pace = 16_000_000, spent, expected;
    private static long ticks, pieces, longest;
    /** Nanoseconds in all slices, and in the first ones of each tick. */
    public static long total, starts;

    /** What a tick has not come to yet. */
    private static boolean entities, tiles, clock, particles;

    public static boolean on() {
        return !OFF;
    }

    /** The current thread, or the game thread if that has lent its turn to this one. */
    public static Thread self() {
        var t = Thread.currentThread();
        return t == other ? game : t;
    }

    /** Whether this is a tick on its own thread. It cannot use the window or OpenGL. */
    public static boolean away() {
        return other != null && Thread.currentThread() == other;
    }

    // ---- The game thread.

    /** Begins the rest of a tick. It goes on at least until this player has moved. */
    public static void begin(Runnable work, Object first) {
        finish();
        if (other == null) {
            game = Thread.currentThread();
            other = new Thread(null, TickSlicer::run, "BTA tick", 16 << 20, false);
            other.setDaemon(true);
            other.start();
        }
        if (first instanceof Entity e) {
            baseX = e.x;
            baseY = e.y;
            baseZ = e.z;
            strideX = e.x - e.xo;
            strideY = e.y - e.yo;
            strideZ = e.z - e.zo;
        }
        tick++;
        ticks++;
        begun = System.nanoTime();
        rest = work;
        quiet = false;
        player = first;
        free = first == null;
        entities = tiles = clock = particles = true;
        spent = 0;
        fresh = true;
        long firstBudget = budget(0);
        lend(LoadingScreenHold.down() ? firstBudget : Math.min(firstBudget, Math.max(FIRST_SLICE, pace / 2)));
    }

    private static long begun;
    /** Between two frames: every part of a tick that has not ended began after this time. */
    public static long idleSince() {
        return rest != null ? begun : System.nanoTime();
    }

    /** Between two frames. */
    public static void slice(float partialTicks, float ticksPerSecond) {
        long now = System.nanoTime();
        pace += (Math.min(now - last, 16_000_000) - pace) / 8;
        last = now;
        length = (long) (1e9 / ticksPerSecond);
        if (rest != null && !fresh) lend(budget(partialTicks));
        fresh = false;
    }

    private static long length = 50_000_000;

    /** Ticks whose time has come, but which have not begun. The original does no more than ten at once either. */
    private static int owed;

    private static long held;
    /** New ones in the last frame, and when nothing was owed last. */
    private static int before;

    private static long since;
    /** After this long it is not one long frame that the world has to make up for: the machine is too slow. */
    private static final long CATCH_UP = 1_500_000_000;

    /**
     * How many ticks to begin in this frame, of which {@code due} are new. After a long frame the
     * original does all that it missed in the next one, which then takes long as well. This
     * begins one per frame, and none before the last one is done, unless the world stays behind.
     * None begin either while the player's surroundings are not {@code ready}.
     */
    public static int due(int due, boolean ours, boolean ready) {
        if (OFF || !ours) {
            due += owed;
            owed = before = 0;
            return Math.min(due, 10);
        }
        owed = Math.min(owed + due, 10);
        int usual = Math.min(due, before);
        before = due;
        if (owed == 0) {
            since = System.nanoTime();
            return 0;
        }
        boolean slow = System.nanoTime() - since > CATCH_UP;
        // The clock drops what it owes beyond ten, so by then a tick begins in any case and waits for what it needs.
        if (rest != null && (starved || owed < (slow ? 4 : 10)) || !ready && owed < 10) {
            held++;
            return 0;
        }
        // If there are several in every frame then there have to be.
        int now = Math.max(Math.max(1, usual), slow ? owed - 3 : 0);
        owed -= now;
        return now;
    }

    /** Whether the last tick has not ended yet. */
    public static boolean busy() {
        return rest != null;
    }

    /** Whether the world is behind the clock. Nothing moves on until it has caught up. */
    public static boolean behind() {
        return owed > 0 || rest != null && !free;
    }

    // ---- Where the player is while the world is behind the clock. A tick that comes late moves the
    // player to where the clock says they are, so until then the camera goes on as in the last one.
    // Standing still and then leaping there is what looks like a stutter, however short the frames are.

    /** Where the player was before the tick that has begun, and how far the one before had moved them. */
    private static double baseX, baseY, baseZ, strideX, strideY, strideZ;

    private static double aheadX, aheadY, aheadZ;
    private static float over;
    /** Ticks to go on for at most. With collisions, blocks as well, or the camera could look into a wall. */
    private static final double FLYING = 3, WALKING = 0.22;

    /** When the game last read the clock that {@code part} is from, which was before the ticks of this frame. */
    public static long read;

    private static final RefreshBeat BEAT = new RefreshBeat();

    /**
     * After the ticks of a frame, right before it is drawn. {@code part} is how far the clock was into
     * a tick when the frame began. Ticks take a different time in every frame, so this counts it in.
     * With {@code vsync} it is the time of the refresh that will show this frame.
     * Returns how far to show the world between two ticks, at most 1.
     */
    public static float settle(Entity self, float part, boolean vsync) {
        over = 0;
        aheadX = aheadY = aheadZ = 0;
        if (OFF || self == null) return part;
        boolean moving = rest != null && !free;
        long now = System.nanoTime();
        if (vsync) now = BEAT.time(now);
        // Without the patch of the clock nobody knows when it was read.
        double passed = read == 0 ? 0 : Math.max(-1, Math.min(1, (now - read) / (double) length));
        double at = Math.max(0, (moving ? owed + 1 : owed) + part + passed);
        if (at <= 1) return (float) at;
        if (!moving) {
            baseX = self.x;
            baseY = self.y;
            baseZ = self.z;
            strideX = self.x - self.xo;
            strideY = self.y - self.yo;
            strideZ = self.z - self.zo;
        }
        double way = Math.max(Math.abs(strideX), Math.max(Math.abs(strideY), Math.abs(strideZ)));
        double far = Math.min(FLYING, at - 1);
        // Somebody who goes this far in a tick has been put there.
        if (way > 30) far = 0;
        else if (!self.hasNoPhysics() && way * far > WALKING) far = WALKING / way;
        over = (float) far;
        aheadX = baseX + strideX * far - self.x;
        aheadY = baseY + strideY * far - self.y;
        aheadZ = baseZ + strideZ * far - self.z;
        return 1;
    }

    /** What to add to the place of the player and of a camera on them. */
    public static double aheadX() {
        return aheadX;
    }

    public static double aheadY() {
        return aheadY;
    }

    public static double aheadZ() {
        return aheadZ;
    }
    /** For how a walking player's head and hand move. */
    public static float sway(float part) {
        return part + Math.min(over, 0.5f);
    }

    private static long budget(float done) {
        // The next tick is waiting for this one.
        if (owed > 0) {
            if (LoadingScreenHold.down()) return TAIL_SLICE * (1 + owed);
            if (System.nanoTime() - since > CATCH_UP) return Math.min(CATCH_SLICE, TAIL_SLICE * (1 + owed));
            return Math.max(Math.min(MOST_SLICE, NEXT_SLICE + LATE_SLICE * owed), Math.min(CATCH_SLICE, pace / 2));
        }
        double frames = (DONE - done) * length / Math.max(pace, 500_000);
        if (frames <= 1) return TAIL_SLICE;
        // More to do than last time: do not leave it all to the end.
        long left = Math.max(expected - spent, expected / 4);
        return Math.min(Math.max(MAX_SLICE, pace / 2), Math.max(LEAST, (long) (left / frames)));
    }

    /** Whatever the last tick still owes. */
    public static void finish() {
        if (rest != null && !running) lend(FOREVER);
    }

    private static final long FOREVER = Long.MAX_VALUE / 2;
    private static boolean hasty, starved;

    /** Whether a tick may let frames pass while it waits for something that other threads prepare. */
    public static boolean patient() {
        return away() && !hasty;
    }

    /**
     * Lets the game draw a frame in the middle of a tick, which cannot go on before a column is
     * finished. Unlike {@link #pause} this may be anywhere in it, so the game thread must not use
     * what World keeps for collisions.
     */
    public static void starve() {
        starved = true;
        starves++;
        back();
        wait(TICK);
        starved = false;
    }

    private static long starves;

    /** {@link ChunkStreamer#noDemand} of the tick. */
    private static boolean quiet;

    private static void lend(long budget) {
        long start = System.nanoTime();
        until = start + budget;
        hasty = budget == FOREVER;
        running = true;
        // What the frame does without must not be missing in a tick.
        boolean calm = ChunkStreamer.noDemand;
        ChunkStreamer.noDemand = quiet;
        Debug.push("slice");
        var frame = Debug.currentProfiler;
        clocks(true, frame);
        try {
            for (; ; ) {
                turn = TICK;
                LockSupport.unpark(other);
                while (turn != GAME) LockSupport.park(TickSlicer.class);
                var task = errand;
                if (task == null) break;
                errand = null;
                try {
                    task.run();
                } catch (Throwable t) {
                    refused = t;
                }
            }
        } finally {
            running = false;
            quiet = ChunkStreamer.noDemand;
            ChunkStreamer.noDemand = calm;
            clocks(false, frame);
            Debug.pop();
        }
        long took = System.nanoTime() - start;
        spent += took;
        total += took;
        if (fresh) starts += took;
        pieces++;
        longest = Math.max(longest, took);
        if (rest != null) return;
        entities = tiles = clock = particles = false;
        player = null;
        long clamped = Math.min(spent, 20_000_000L);
        expected += (clamped - expected) / (clamped > expected ? 4 : 8);
        var t = failure;
        failure = null;
        if (t != null) TickSlicer.<RuntimeException>raise(t);
    }

    // BTA's profiler has one stack, which each frame starts afresh. A tick that
    // has stopped keeps its part, with all clocks in it standing still.
    private static Debug.Profiler ground, section;

    private static void clocks(boolean go, Debug.Profiler frame) {
        if (section == null) ground = section = frame;
        long now = System.nanoTime();
        if (!go) section = Debug.currentProfiler;
        for (var p = section; p != null && p != ground; p = p.parent) {
            if (!go) p.time += now - p.startTime;
            p.startTime = now;
        }
        Debug.currentProfiler = go ? section : frame;
        if (!go && rest == null) section = null;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void raise(Throwable t) throws T {
        throw (T) t;
    }

    // ---- The tick.

    private static void run() {
        for (; ; ) {
            wait(TICK);
            try {
                rest.run();
            } catch (Throwable t) {
                failure = t;
            }
            rest = null;
            back();
        }
    }

    private static void back() {
        turn = GAME;
        LockSupport.unpark(game);
    }

    private static void wait(int whose) {
        while (turn != whose) LockSupport.park(TickSlicer.class);
    }

    /** A tick may stop here. Nothing it holds may come from a pool, and no lock. */
    public static void pause() {
        if (System.nanoTime() < until || Thread.currentThread() != other) return;
        if (!free) {
            if (entities && ((Moved) player).btaopt$moved() != tick) return;
            free = true;
        }
        back();
        wait(TICK);
    }

    /** Has the game thread do something that a tick must not do itself, and waits for it. */
    public static void errand(Runnable task) {
        errand = task;
        back();
        wait(TICK);
        var t = refused;
        refused = null;
        if (t != null) TickSlicer.<RuntimeException>raise(t);
    }

    public static int tick() {
        return tick;
    }

    public static void entitiesDone() {
        if (away()) entities = false;
    }

    public static void tilesDone() {
        if (away()) tiles = false;
    }

    public static void clockDone() {
        if (away()) clock = false;
    }

    // ---- How far between two ticks to show things. What has yet to move goes on
    // as it did in the last tick, or it would stand still for a frame or two and
    // then jump. That is seldom far off, and this tick begins where that one ended.

    public static float entity(Object entity, float part) {
        // Beyond the last tick, part is 1. The player has to stay in front of the camera.
        if (entities && ((Moved) entity).btaopt$moved() != tick) return 1 + Math.min(part, 0.3f);
        return over == 0 ? part : 1 + (entity instanceof PlayerLocal ? over : Math.min(over, 0.3f));
    }

    public static float tile(float part) {
        return tiles ? 1 + Math.min(part, 0.3f) : part + Math.min(over, 0.3f);
    }

    public static float particle(float part) {
        return particles ? 1 + part : part + Math.min(over, 1);
    }
    /** For what shows the age of a particle together with the place of something else. */
    public static boolean late() {
        return particles && !away();
    }
    /** The sun and all that depends on it. */
    public static float clock(float part) {
        return clock && part > 0 && !away() ? 1 : part;
    }

    public static String stats() {
        return "SLICES ticks=" + ticks + " pieces=" + pieces + " first_us=" + starts / 1000 / Math.max(ticks, 1)
                + " expected_us=" + expected / 1000 + " longest_us=" + longest / 1000 + " held=" + held + " starved="
                + starves;
    }
}
