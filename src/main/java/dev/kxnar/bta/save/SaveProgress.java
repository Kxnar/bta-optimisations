package dev.kxnar.bta.save;

import net.minecraft.core.world.ProgressListener;

/** Local final saves can admit the entire queue in less than one progress
 * refresh. Keep slow saves visible. Forward start and stop as a balanced pair. */
public final class SaveProgress implements ProgressListener {
    private final ProgressListener screen;
    private final long start;
    private String stage;
    private boolean shown;

    public SaveProgress(ProgressListener screen, long start) {
        this.screen = screen;
        this.start = start;
    }

    public void progressStart(String title) {
        screen.progressStart(title);
    }

    public void progressStop() {
        screen.progressStop();
    }

    public void progressStage(String text) {
        if (shown) screen.progressStage(text);
        else {
            stage = text;
            refresh(System.nanoTime());
        }
    }

    public void progressStagePercentage(int percentage) {
        if (!shown) refresh(System.nanoTime());
        if (shown) screen.progressStagePercentage(percentage);
    }

    public void refresh(long now) {
        if (now - start >= 20_000_000L) show();
    }

    public void show() {
        if (!shown && stage != null) {
            shown = true;
            screen.progressStage(stage);
        }
    }
}
