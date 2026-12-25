package dev.kxnar.bta.threads;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.management.ManagementFactory;

/** How much processor time one thread has needed. Always ask from the same thread. */
public final class ThreadCpuTime {
    private static RandomAccessFile file;
    private static boolean tried;
    private static final byte[] line = new byte[64];

    private ThreadCpuTime() {}

    /** Nanoseconds the calling thread has run, and on Linux also those it was ready to run but had no processor. */
    public static long used() {
        try {
            if (!tried) {
                tried = true;
                // This link points to the thread that opens it.
                file = new RandomAccessFile("/proc/thread-self/schedstat", "r");
            }
            if (file != null) {
                file.seek(0);
                return parse(line, file.read(line));
            }
        } catch (IOException elsewhere) {
            file = null;
        }
        var threads = ManagementFactory.getThreadMXBean();
        return threads.isCurrentThreadCpuTimeSupported() ? threads.getCurrentThreadCpuTime() : 0;
    }

    /** The sum of the first two numbers. */
    public static long parse(byte[] text, int length) {
        long sum = 0, value = 0;
        for (int i = 0, n = 0; i < length && n < 2; i++) {
            if (text[i] >= '0' && text[i] <= '9') value = value * 10 + text[i] - '0';
            else {
                sum += value;
                value = 0;
                n++;
            }
        }
        return sum;
    }
}
