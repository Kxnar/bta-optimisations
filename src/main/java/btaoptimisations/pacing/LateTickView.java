package btaoptimisations.pacing;

import net.minecraft.client.entity.player.PlayerLocal;
import net.minecraft.core.entity.Entity;

/**
 * What frames show while a tick is late or only half done. All methods are for the game thread.
 *
 * <p>The world moves in ticks. In between, BTA draws everything on its way from where it was before the last tick to where
 * it is now. "partialTick" says how far along that way, from 0 to 1. Once it has reached 1 and the next tick is still not
 * done, everything would stand still and then jump, which looks like stutter however fast the frames are.
 *
 * <p>So this lets things go on as they moved in the last tick, for a short time. That is a guess, but seldom a bad one, and
 * the next tick starts from the real place anyway.
 */
public final class LateTickView {
    private LateTickView() {}

    private static final double MAX_AHEAD_TICKS = 3;
    /** For a player who can collide with blocks. With more, the camera could look into a wall. */
    private static final double MAX_AHEAD_BLOCKS = 0.22;
    /** A player who moved further than this in one tick was teleported, and does not go on like that. */
    private static final double TELEPORT_BLOCKS = 30;
    /** For everything but the player. */
    private static final float MAX_AHEAD_TICKS_OF_OTHERS = 0.3f;

    private static final RefreshBeat REFRESH_BEAT = new RefreshBeat();

    /** When the game last read the clock that gives it the partial tick, or 0 if FrameClockMixin is off. */
    private static long clockReadAt;

    /** Where the player was after the last complete tick, and how far that tick had moved them. */
    private static double baseX, baseY, baseZ, strideX, strideY, strideZ;

    /** For how many ticks the player goes on in this frame, or 0. */
    private static float aheadTicks;
    /** How far that is from where the player is in the world. */
    private static double aheadX, aheadY, aheadZ;

    static void tickBegins(Object player) {
        if (player instanceof Entity entity) rememberStride(entity);
    }

    private static void rememberStride(Entity player) {
        baseX = player.x;
        baseY = player.y;
        baseZ = player.z;
        strideX = player.x - player.xo;
        strideY = player.y - player.yo;
        strideZ = player.z - player.zo;
    }

    /** To be used in place of System.nanoTime where BTA works out the partial tick. */
    public static long readClock() {
        return clockReadAt = System.nanoTime();
    }

    /**
     * Decides how far ahead to show the player. Call this right before the frame is drawn, because the ticks that ran since
     * the frame began took some time as well.
     *
     * @param partialTick what BTA worked out at the beginning of the frame
     * @param vsync whether to use {@link RefreshBeat}
     * @return the partial tick to draw the world with, at most 1
     */
    public static float placePlayer(Entity player, float partialTick, boolean vsync) {
        aheadTicks = 0;
        aheadX = aheadY = aheadZ = 0;
        if (!TickSlicer.enabled() || player == null) return partialTick;
        boolean stillToMove = TickSlicer.playerStillToMove();
        double sinceLastMove = TickBacklog.overdueTicks() + (stillToMove ? 1 : 0) + partialTick + sinceClockRead(vsync);
        sinceLastMove = Math.max(0, sinceLastMove);
        if (sinceLastMove <= 1) return (float) sinceLastMove;
        if (!stillToMove) rememberStride(player);
        double ahead = limitAhead(player, sinceLastMove - 1);
        aheadTicks = (float) ahead;
        aheadX = baseX + strideX * ahead - player.x;
        aheadY = baseY + strideY * ahead - player.y;
        aheadZ = baseZ + strideZ * ahead - player.z;
        return 1;
    }

    /** How much time has passed since {@link #readClock}, in ticks. */
    private static double sinceClockRead(boolean vsync) {
        long now = System.nanoTime();
        if (vsync) now = REFRESH_BEAT.time(now);
        if (clockReadAt == 0) return 0;
        return Math.max(-1, Math.min(1, (now - clockReadAt) / (double) TickSlicer.tickLength()));
    }

    private static double limitAhead(Entity player, double ticks) {
        double stride = Math.max(Math.abs(strideX), Math.max(Math.abs(strideY), Math.abs(strideZ)));
        if (stride > TELEPORT_BLOCKS) return 0;
        ticks = Math.min(MAX_AHEAD_TICKS, ticks);
        boolean collides = !player.hasNoPhysics();
        return collides && stride * ticks > MAX_AHEAD_BLOCKS ? MAX_AHEAD_BLOCKS / stride : ticks;
    }

    // ---- What to add to the position of the player, and of a camera that follows them.

    public static double aheadX() {
        return aheadX;
    }

    public static double aheadY() {
        return aheadY;
    }

    public static double aheadZ() {
        return aheadZ;
    }

    // ---- The partial tick to use for different things. More than 1 means that they go on beyond the last tick.

    /** For how the head and the hand of a walking player move. */
    public static float walking(float partialTick) {
        return partialTick + Math.min(aheadTicks, 0.5f);
    }

    public static float entity(Object entity, float partialTick) {
        boolean isStillToMove = TickSlicer.entitiesPending
                && ((TickSlicer.TickStamped) entity).btaopt$lastTick() != TickSlicer.tickNumber();
        if (isStillToMove) return 1 + Math.min(partialTick, MAX_AHEAD_TICKS_OF_OTHERS);
        if (aheadTicks == 0) return partialTick;
        return 1 + (entity instanceof PlayerLocal ? aheadTicks : Math.min(aheadTicks, MAX_AHEAD_TICKS_OF_OTHERS));
    }

    public static float blockEntity(float partialTick) {
        if (TickSlicer.blockEntitiesPending) return 1 + Math.min(partialTick, MAX_AHEAD_TICKS_OF_OTHERS);
        return partialTick + Math.min(aheadTicks, MAX_AHEAD_TICKS_OF_OTHERS);
    }

    public static float particle(float partialTick) {
        return TickSlicer.particlesPending ? 1 + partialTick : partialTick + Math.min(aheadTicks, 1);
    }

    /** Whether particles are one tick younger than they should be. Matters for those that follow something else. */
    public static boolean particlesLate() {
        return TickSlicer.particlesPending && !TickSlicer.onTickThread();
    }

    /** For the sun and everything that depends on it. */
    public static float sky(float partialTick) {
        return TickSlicer.clockPending && partialTick > 0 && !TickSlicer.onTickThread() ? 1 : partialTick;
    }
}
