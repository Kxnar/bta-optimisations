package dev.kxnar.bta.site;

import dev.kxnar.bta.threads.ThreadCpuTime;
import java.nio.charset.StandardCharsets;

public final class LoadTests {
    private static long parse(String line) {
        byte[] text = line.getBytes(StandardCharsets.US_ASCII);
        return ThreadCpuTime.parse(text, text.length);
    }

    public static void run() {
        assert parse("123456789012 345 77\n") == 123456789357L;
        assert parse("0 0 0\n") == 0;
        long before = ThreadCpuTime.used(), until = System.nanoTime() + 30_000_000;
        while (System.nanoTime() < until) Thread.onSpinWait();
        long spent = ThreadCpuTime.used() - before;
        assert spent > 5_000_000 && spent < 2_000_000_000L : spent;
        System.out.println("Thread time passed");
    }
}
