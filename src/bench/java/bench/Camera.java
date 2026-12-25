package bench;

import static bench.Bench.game;

/** Where the benchmark holds the player. */
final class Camera {
    private Camera() {}

    /** A place in the air near which everything happens. */
    static double x, y, z;

    /** Above the ground at the player. */
    static void startHere() {
        x = game.thePlayer.x;
        z = game.thePlayer.z;
        int ground = game.currentWorld.getHeightValue((int) Math.floor(x), (int) Math.floor(z));
        y = Math.max(game.thePlayer.y, ground) + 18;
    }

    static void look(double yaw, double pitch) {
        put(x, y, z, yaw, pitch);
    }

    /** Higher up, for new terrain, which may have mountains. */
    static void lookFromAbove(double yaw, double pitch) {
        put(x, y + 12, z, yaw, pitch);
    }

    static void put(double x, double y, double z, double yaw, double pitch) {
        var player = game.thePlayer;
        player.xd = player.yd = player.zd = 0;
        player.moveTo(x, y, z, (float) yaw, (float) pitch);
        player.xo = x;
        player.yo = y;
        player.zo = z;
    }
}
