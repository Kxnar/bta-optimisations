package btaoptimisations.save;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.world.ProgressListener;
import org.junit.jupiter.api.Test;

/** The progress bar of a save, which only appears if the save takes a while. */
class SaveProgressTest {
    private final List<String> shown = new ArrayList<>();
    private final ProgressListener screen = new ProgressListener() {
        @Override
        public void progressStart(String title) {
            shown.add(title);
        }

        @Override
        public void progressStage(String stage) {
            shown.add(stage);
        }

        @Override
        public void progressStagePercentage(int percent) {
            shown.add(percent + "%");
        }

        @Override
        public void progressStop() {
            shown.add("stop");
        }
    };
    private final long later = System.nanoTime() + 1_000_000_000L;

    @Test
    void aQuickSaveShowsNoDetails() {
        var progress = new SaveProgress(screen, later);
        progress.progressStart("save");
        progress.progressStage("chunks");
        progress.progressStagePercentage(50);
        progress.progressStop();
        assertEquals(List.of("save", "stop"), shown);
    }

    @Test
    void aSlowSaveCatchesUp() {
        var progress = new SaveProgress(screen, later);
        progress.progressStart("save");
        progress.progressStage("chunks");
        progress.showIfSlow(later + 20_000_000L);
        progress.progressStagePercentage(20);
        progress.show();
        progress.progressStop();
        assertEquals(List.of("save", "chunks", "20%", "stop"), shown);
    }
}
