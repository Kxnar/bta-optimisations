package bench;

import java.lang.management.ManagementFactory;
import javax.management.JMException;
import javax.management.ObjectName;

/** Prints which kinds of objects fill the memory of the game, including those that nobody uses any more. */
final class Heap {
    private Heap() {}

    static void print(String step) throws JMException {
        var histogram = (String) ManagementFactory.getPlatformMBeanServer()
                .invoke(
                        new ObjectName("com.sun.management:type=DiagnosticCommand"),
                        "gcClassHistogram",
                        new Object[] {new String[0]},
                        new String[] {String[].class.getName()});
        System.out.println("BENCH heap after " + step);
        histogram.lines().limit(32).forEach(line -> System.out.println("BENCH heap " + line));
    }
}
