package dev.kxnar.bta.startup;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.util.Map;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * The option {@code -Dbtaopt.audit=true}. Wherever we get a result in another way than BTA, the audit gets it in BTA's
 * way as well and compares the two while somebody plays. That is slow, so never measure anything with it. When the
 * game ends, it says how often each result was compared. One that is not in this list was not tested at all.
 */
public final class Audit {
    private Audit() {}

    public static final boolean ON = Boolean.getBoolean("btaopt.audit");

    private static final Map<String, LongAdder> COUNTS = new ConcurrentSkipListMap<>();

    static {
        if (ON) Runtime.getRuntime().addShutdownHook(new Thread(Audit::printCounts));
    }

    /**
     * Only call this if the audit is {@link #ON}.
     *
     * @param result what was compared, in the plural. It should always be the same text, not one with coordinates.
     */
    public static void check(String result, boolean isSame) {
        if (!isSame) throw new AssertionError("not the same as in BTA: " + result);
        COUNTS.computeIfAbsent(result, name -> new LongAdder()).increment();
    }

    private static void printCounts() {
        // BTA sends System.out to its log, which may have been closed by now.
        var out = new PrintStream(new FileOutputStream(FileDescriptor.out), true);
        out.println("[BTA Optimisations] Compared with BTA: " + COUNTS);
    }
}
