package dev.kxnar.bta.save;

import net.minecraft.core.world.ProgressListener;

/** The progress of the last save, which is only worth drawing if it takes longer than a frame or so. */
public final class SaveProgress implements ProgressListener {
    private static final long HIDDEN_NANOS = 20_000_000;

    private final ProgressListener screen;
    private final long start;
    private String stage;
    private boolean shown;

    public SaveProgress(ProgressListener screen, long start) {
        this.screen = screen;
        this.start = start;
    }

    @Override
    public void progressStart(String title) {
        screen.progressStart(title);
    }

    @Override
    public void progressStop() {
        screen.progressStop();
    }

    @Override
    public void progressStage(String text) {
        if (shown) screen.progressStage(text);
        else {
            stage = text;
            showIfSlow(System.nanoTime());
        }
    }

    @Override
    public void progressStagePercentage(int percentage) {
        if (!shown) showIfSlow(System.nanoTime());
        if (shown) screen.progressStagePercentage(percentage);
    }

    void showIfSlow(long now) {
        if (now - start >= HIDDEN_NANOS) show();
    }

    public void show() {
        if (shown || stage == null) return;
        shown = true;
        screen.progressStage(stage);
    }
}
