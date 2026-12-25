package bench;

/**
 * Moves the camera over new terrain at an even speed, by the clock. This always covers the same distance, but it
 * cannot see whether the game moves the player evenly, which is what {@link Gliding} is for.
 */
final class Flying extends Step {
    private final WorldInView.SlowCount count = new WorldInView.SlowCount();

    @Override
    boolean frame(long now, double seconds) throws Exception {
        // With SWING it turns around every second, so the same columns come and go.
        double distance = Options.SPEED * (Options.SWING ? Math.abs((seconds + 1) % 2 - 1) : seconds);
        Camera.put(Camera.x + distance, Camera.y + 12, Camera.z, 270 + 20 * Math.sin(seconds), 18);
        int missing = count.go();
        if (missing >= 0) times.addHoles(missing / (double) WorldInView.sections());
        if (now - times.start < Options.FLYING) return false;
        times.print("fly", now);
        if (!Options.SWING) Camera.x += distance;
        return true;
    }
}
