package bench;

/** From the moment the player sees the new world until everything in range is there. */
final class Loading extends Step {
    private FullView view;
    private boolean isComplete;

    @Override
    boolean frame(long now, double seconds) throws Exception {
        if (view == null) view = new FullView("fill", times);
        Camera.look(seconds * 36 % 360, 20);
        isComplete = isComplete || view.isComplete(now);
        // Java compiles for a while longer. A client that loads fast should not be measured with slower code for it.
        boolean isOver = isComplete && now - times.start >= Options.LOADING;
        if (isOver && Options.SURVIVAL_KIT) SurvivalKit.give();
        return isOver;
    }
}
