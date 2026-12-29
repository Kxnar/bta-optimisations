package dev.kxnar.bta.save;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.kxnar.bta.worldgen.ChunkPipeline;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class SaveThreadTest {
    @Test
    void writerFailureReachesAnAlreadyWaitingPipelineAndLaterReaders() throws Exception {
        var pipeline = new ChunkPipeline(null, null, null);
        var jobs = ChunkPipeline.class.getDeclaredField("runningJobs");
        jobs.setAccessible(true);
        jobs.setInt(pipeline, 1);
        var failure = SaveThread.class.getDeclaredField("failure");
        failure.setAccessible(true);
        var previous = failure.get(null);
        var cause = new OutOfMemoryError("test save thread");
        var flush = new FutureTask<Void>(() -> pipeline.flush(null), null);
        var waiter = new Thread(flush);
        waiter.setDaemon(true);
        try {
            waiter.start();
            long start = System.nanoTime();
            while (waiter.getState() != Thread.State.TIMED_WAITING && waiter.getState() != Thread.State.WAITING) {
                assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(3));
                Thread.sleep(1);
            }
            SaveThread.failed(cause);
            var error = assertThrows(ExecutionException.class, () -> flush.get(3, TimeUnit.SECONDS));
            assertSame(cause, error.getCause().getCause());
            assertSame(
                    cause,
                    assertThrows(IllegalStateException.class, WorldCloser::await)
                            .getCause());
            assertSame(
                    cause,
                    assertThrows(IllegalStateException.class, () -> SaveThread.hasToWrite(null, 0, 0))
                            .getCause());
        } finally {
            failure.set(null, previous);
        }
    }
}
