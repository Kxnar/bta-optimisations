package bench;

/** Goes to new terrain and is over as soon as the nearest of it is loaded, so the rest is still being made. */
final class HurryAway extends Step {
    @Override
    void begin() {
        Camera.x += 3000;
    }

    @Override
    boolean frame(long now, double seconds) {
        Camera.lookFromAbove(45, 20);
        return times.count() >= 30 && WorldInView.areColumnsAroundLoaded();
    }
}
