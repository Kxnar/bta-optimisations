package dev.kxnar.bta.pacing;

import net.minecraft.client.entity.player.PlayerLocal;
import net.minecraft.core.entity.Entity;

/**
 * What frames show while a tick is late or only half done.
 *
 * The original draws everything between its place before the last tick and its place after it. A tick that comes
 * late moves the player to where the clock says they are, so until then the camera goes on as in the last one.
 * Standing still and then leaping there is what looks like a stutter, however short the frames are. The same goes
 * for whatever the tick under way has yet to move: it goes on as it did, or it would stand still for a frame or two
 * and then jump. That is seldom far off, and this tick begins where that one ended.
 *
 * All methods are for the game thread, and "partialTick" is how far a frame is between two ticks, from 0 to 1.
 */
public final class LateTickView {
    private LateTickView() {}

    /** For how many ticks somebody who flies goes on at most. */
    private static final double MAX_AHEAD_TICKS = 3;
    /** For how many blocks somebody who walks goes on at most, or the camera could look into a wall. */
    private static final double MAX_AHEAD_BLOCKS = 0.22;
    /** Somebody who goes this far in a tick has been put there. */
    private static final double TELEPORT_BLOCKS = 30;
    /** For how long others go on at most. */
    private static final float OTHERS_AHEAD_TICKS = 0.3f;

    private static final RefreshBeat REFRESH_BEAT = new RefreshBeat();

    /** When the game last read the clock that gives it the partial tick, or 0 if FrameClockMixin is off. */
    private static long clockReadAt;

    /** Where the player was before the tick that has begun, and how far the one before had moved them. */
    private static double baseX, baseY, baseZ, strideX, strideY, strideZ;

    /** For how many ticks the player goes on in this frame, and how far that is from where the world has them. */
    private static float aheadTicks;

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

    /** Reads the clock that the partial tick comes from. */
    public static long readClock() {
        return clockReadAt = System.nanoTime();
    }

    /**
     * After the ticks of a frame, right before it is drawn: decides how far ahead to show the player. Ticks
     * take a different time in every frame, so this counts it in.
     *
     * @param partialTick how far the clock was into a tick when the frame began
     * @param vsync whether to go by the time of the refresh that will show this frame
     * @return how far to show the world between two ticks, at most 1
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

    /** In ticks. */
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

    // ---- What to add to the place of the player and of a camera on them.

    public static double aheadX() {
        return aheadX;
    }

    public static double aheadY() {
        return aheadY;
    }

    public static double aheadZ() {
        return aheadZ;
    }

    // ---- The partial tick to use for different things instead of the frame's own.

    /** For how a walking player's head and hand move. */
    public static float walking(float partialTick) {
        return partialTick + Math.min(aheadTicks, 0.5f);
    }

    public static float entity(Object entity, float partialTick) {
        // Beyond the last tick, partialTick is 1. The player has to stay in front of the camera.
        if (TickSlicer.entitiesPending
                && ((TickSlicer.TickStamped) entity).btaopt$lastTick() != TickSlicer.tickNumber())
            return 1 + Math.min(partialTick, OTHERS_AHEAD_TICKS);
        if (aheadTicks == 0) return partialTick;
        return 1 + (entity instanceof PlayerLocal ? aheadTicks : Math.min(aheadTicks, OTHERS_AHEAD_TICKS));
    }

    public static float blockEntity(float partialTick) {
        if (TickSlicer.blockEntitiesPending) return 1 + Math.min(partialTick, OTHERS_AHEAD_TICKS);
        return partialTick + Math.min(aheadTicks, OTHERS_AHEAD_TICKS);
    }

    public static float particle(float partialTick) {
        return TickSlicer.particlesPending ? 1 + partialTick : partialTick + Math.min(aheadTicks, 1);
    }

    /** For what shows the age of a particle together with the place of something else. */
    public static boolean particlesLate() {
        return TickSlicer.particlesPending && !TickSlicer.onTickThread();
    }

    /** The sun and all that depends on it. */
    public static float sky(float partialTick) {
        return TickSlicer.clockPending && partialTick > 0 && !TickSlicer.onTickThread() ? 1 : partialTick;
    }
}
