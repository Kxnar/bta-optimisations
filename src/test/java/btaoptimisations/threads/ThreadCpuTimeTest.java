package btaoptimisations.threads;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class ThreadCpuTimeTest {
    private static long parse(String line) {
        byte[] text = line.getBytes(StandardCharsets.US_ASCII);
        return ThreadCpuTime.parse(text, text.length);
    }

    @Test
    void addsTheFirstTwoNumbersOfSchedstat() {
        assertEquals(123456789357L, parse("123456789012 345 77\n"));
        assertEquals(0, parse("0 0 0\n"));
    }

    @Test
    void countsWorkOfThisThread() {
        long before = ThreadCpuTime.used(), until = System.nanoTime() + 30_000_000;
        while (System.nanoTime() < until) Thread.onSpinWait();
        long used = ThreadCpuTime.used() - before;
        assertTrue(used > 5_000_000 && used < 2_000_000_000L, used + " ns");
    }
}
