package btaoptimisations.threads;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.management.ManagementFactory;

/** Measures how much processor time a single thread needs. Only that one thread may ever call it. */
public final class ThreadCpuTime {
    private static RandomAccessFile file;
    private static boolean hasTriedToOpen;
    private static final byte[] line = new byte[64];

    private ThreadCpuTime() {}

    /**
     * Nanoseconds that the calling thread has run. On Linux this includes the time it was ready to run but had to wait for
     * a processor.
     */
    public static long used() {
        try {
            if (!hasTriedToOpen) {
                hasTriedToOpen = true;
                // The link leads to whichever thread opens it, and stays there.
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

    /** Reads a line of schedstat, which is "nanosRunning nanosWaiting slices", and adds up the first two numbers. */
    public static long parse(byte[] text, int length) {
        long sum = 0, number = 0;
        for (int i = 0, numbersRead = 0; i < length && numbersRead < 2; i++) {
            if (text[i] >= '0' && text[i] <= '9') number = number * 10 + text[i] - '0';
            else {
                sum += number;
                number = 0;
                numbersRead++;
            }
        }
        return sum;
    }
}
