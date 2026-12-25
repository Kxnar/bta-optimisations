package bench;

/** Goes far away at once, to terrain that nobody has seen, and waits until all of it is there. */
final class Jump extends Step {
    /** The renderer needs a few frames to notice. */
    private static final int FIRST_FRAMES = 8;

    private final int number;
    private FullView view;

    Jump(int number) {
        this.number = number;
    }

    @Override
    void begin() {
        Camera.x += 6000;
        Camera.z += 4000;
    }

    @Override
    boolean frame(long now, double seconds) throws Exception {
        if (view == null) view = new FullView("jump" + number, times);
        Camera.lookFromAbove(seconds * 36 % 360, 20);
        return times.count() >= FIRST_FRAMES && view.isComplete(now);
    }
}
