import java.util.*;

/** Keeps as many threads busy as asked, the way compilers and other games do: with work, garbage and pauses. Ends with its input. */
public final class Churn {
    static volatile long sink;

    public static void main(String[] args) throws Exception {
        for (int i = Integer.parseInt(args[0]); i > 0; i--) {
            long seed = i;
            var t = new Thread(() -> {
                var random = new Random(seed);
                int[] table = new int[1 << 21];
                for (; ; ) {
                    long end = System.nanoTime() + (5 + random.nextInt(200)) * 1_000_000L;
                    while (System.nanoTime() < end) {
                        var words = new HashMap<Integer, int[]>();
                        for (int k = 0; k < 2000; k++) words.put(random.nextInt(), new int[16]);
                        int at = random.nextInt();
                        for (int k = 0; k < 100_000; k++) {
                            at = at * 1664525 + 1013904223;
                            table[at >>> 11] += at;
                        }
                        sink += words.size();
                    }
                    try {
                        Thread.sleep(random.nextInt(8));
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            });
            t.setDaemon(true);
            t.start();
        }
        while (System.in.read() >= 0) {}
    }
}
