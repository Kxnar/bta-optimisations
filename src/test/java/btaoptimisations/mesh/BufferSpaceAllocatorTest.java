package btaoptimisations.mesh;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** Handing out ranges of a large buffer. */
class BufferSpaceAllocatorTest {
    @Test
    void neverHandsOutARangeTwiceAndMergesEveryGap() {
        var random = new Random(123);
        for (int unit : new int[] {16, 28}) {
            var space = new BufferSpaceAllocator(unit);
            var live = new TreeMap<Long, Long>();
            long used = 0;
            for (int test = 0; test < 200000; test++) {
                if (live.isEmpty() || random.nextInt(100) < (test / 20000 % 2 == 0 ? 55 : 45)) {
                    long size = (long) unit * (1 + random.nextInt(random.nextBoolean() ? 8 : 400)),
                            at = space.take(size);
                    var before = live.floorEntry(at);
                    var after = live.ceilingEntry(at);
                    assertTrue(at % unit == 0 && (before == null || before.getKey() + before.getValue() <= at));
                    assertTrue(after == null || at + size <= after.getKey());
                    live.put(at, size);
                    used += size;
                } else {
                    Long at = live.floorKey((long) (random.nextDouble() * space.top()));
                    if (at == null) at = live.firstKey();
                    long size = live.remove(at);
                    space.free(at, size);
                    used -= size;
                }
                var last = live.lastEntry();
                assertTrue(space.used() == used && space.top() == (last == null ? 0 : last.getKey() + last.getValue()));
            }
            while (!live.isEmpty()) {
                var entry = live.pollFirstEntry();
                space.free(entry.getKey(), entry.getValue());
            }
            assertTrue(space.top() == 0 && space.used() == 0 && space.take(unit) == 0);
        }
    }
}
