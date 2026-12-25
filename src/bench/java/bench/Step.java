package bench;

/** One part of a run. {@link Bench} makes a new one for each time, so it always starts with empty fields. */
abstract class Step {
    /** Since the step began. */
    FrameTimes times;

    /** The step before is over, and this one begins with the next frame. */
    void begin() throws Exception {}

    /**
     * Called at the start of each frame, before the game's own work.
     *
     * @param now what System.nanoTime() says
     * @param seconds since the step began
     * @return whether the step is over
     */
    abstract boolean frame(long now, double seconds) throws Exception;
}
