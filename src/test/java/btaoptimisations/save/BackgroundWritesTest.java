package btaoptimisations.save;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Files are written in the background, one after the other, and whoever reads them waits for that. */
class BackgroundWritesTest {
    private final BackgroundWrites writes = new BackgroundWrites();

    @Test
    void waitsForAllWritesInOrderEvenIfInterrupted() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var written = new ArrayList<Integer>();
        writes.submit(() -> {
            entered.countDown();
            release.await();
        });
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        for (int i = 0; i < 63; i++) {
            int value = i;
            writes.submit(() -> written.add(value));
        }
        var interrupted = new AtomicBoolean();
        var reader = new Thread(() -> {
            Thread.currentThread().interrupt();
            writes.await();
            interrupted.set(Thread.currentThread().isInterrupted());
        });
        reader.start();
        reader.join(30);
        assertTrue(reader.isAlive());
        assertTrue(writes.isBusy());
        assertTrue(written.isEmpty());
        release.countDown();
        reader.join(5000);
        assertFalse(reader.isAlive());
        assertTrue(interrupted.get(), "the interruption must not get lost");
        assertFalse(writes.isBusy());
        assertEquals(IntStream.range(0, 63).boxed().toList(), written);
    }

    @Test
    void reportsAFailedWriteToEveryReader() {
        var failure = new IOException("simulated");
        writes.submit(() -> {
            throw failure;
        });
        for (int i = 0; i < 2; i++)
            assertSame(
                    failure,
                    assertThrows(IllegalStateException.class, writes::await).getCause());
    }
}
