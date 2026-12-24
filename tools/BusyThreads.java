import java.util.HashMap;
import java.util.Random;

/**
 * Keeps as many threads busy as asked, the way compilers and other games do: with calculations, garbage and pauses. It
 * ends when its input does.
 */
public final class BusyThreads {
    /** Something has to use the results, or Java would leave out the work. */
    private static volatile long result;

    public static void main(String[] args) throws Exception {
        for (int i = Integer.parseInt(args[0]); i > 0; i--) {
            var random = new Random(i);
            var thread = new Thread(() -> work(random));
            thread.setDaemon(true);
            thread.start();
        }
        while (System.in.read() >= 0) {}
    }

    private static void work(Random random) {
        int[] table = new int[1 << 21];
        while (true) {
            long end = System.nanoTime() + (5 + random.nextInt(200)) * 1_000_000L;
            while (System.nanoTime() < end) {
                var objects = new HashMap<Integer, int[]>();
                for (int i = 0; i < 2000; i++) objects.put(random.nextInt(), new int[16]);
                for (int i = 0; i < 100_000; i++) table[random.nextInt(table.length)]++;
                result += objects.size() + table[0];
            }
            try {
                Thread.sleep(random.nextInt(8));
            } catch (InterruptedException e) {
                return;
            }
        }
    }
}
