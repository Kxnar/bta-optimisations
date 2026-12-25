package bench;

/** A few frames of standing still, for whatever the step before has left to do. */
final class Pause extends Step {
    @Override
    boolean frame(long now, double seconds) {
        Camera.lookFromAbove(45, 20);
        return times.count() >= 30;
    }
}
