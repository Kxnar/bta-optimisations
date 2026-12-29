package dev.kxnar.bta.worldgen;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class ChunkPipelineTest {
    @Test
    void savingReportsTheFailureEvenIfAWorkerNeverReportedCompletion() throws ReflectiveOperationException {
        var pipeline = new ChunkPipeline(null, null, null);
        // Reproduce the state left by a worker running out of memory without exhausting the test JVM.
        var failure = new OutOfMemoryError("test worker");
        var cause = ChunkPipeline.class.getDeclaredField("failure");
        cause.setAccessible(true);
        cause.set(pipeline, failure);
        var jobs = ChunkPipeline.class.getDeclaredField("runningJobs");
        jobs.setAccessible(true);
        jobs.setInt(pipeline, 1);

        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            var error = assertThrows(IllegalStateException.class, () -> pipeline.flush(null));
            assertSame(failure, error.getCause());
        });
    }
}
