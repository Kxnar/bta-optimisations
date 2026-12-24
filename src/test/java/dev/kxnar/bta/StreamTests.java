package dev.kxnar.bta;

import dev.kxnar.bta.mesh.BufferSpaceAllocator;
import dev.kxnar.bta.save.RegionOutput;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Random;
import java.util.TreeMap;
import java.util.zip.DeflaterOutputStream;

final class StreamTests {
    static void run() throws IOException {
        var rng = new Random(123);
        for (int n : new int[] {0, 1, 512, 8192, 123456, 300000, 63}) {
            byte[] input = new byte[n];
            rng.nextBytes(input);
            var expected = new ByteArrayOutputStream();
            var actual = new ByteArrayOutputStream();
            try (var original = new DeflaterOutputStream(expected);
                    var out = new RegionOutput(actual)) {
                for (int pos = 0; pos < n; pos += 37) {
                    original.write(input, pos, Math.min(37, n - pos));
                    out.write(input, pos, Math.min(37, n - pos));
                }
                try (var nested = new RegionOutput(OutputStream.nullOutputStream())) {
                    nested.write(input);
                }
            }
            assert Arrays.equals(expected.toByteArray(), actual.toByteArray());
            try (var out = new RegionOutput(new OutputStream() {
                public void write(int value) throws IOException {
                    throw new IOException("simulated");
                }
            })) {
                out.write(42);
            } catch (IOException expectedFailure) {
                assert "simulated".equals(expectedFailure.getMessage());
            }
        }
        // Never hands out the same range twice, and merges every gap it gets back.
        for (int unit : new int[] {16, 28}) {
            var space = new BufferSpaceAllocator(unit);
            var live = new TreeMap<Long, Long>();
            long used = 0;
            for (int test = 0; test < 200000; test++) {
                if (live.isEmpty() || rng.nextInt(100) < (test / 20000 % 2 == 0 ? 55 : 45)) {
                    long size = (long) unit * (1 + rng.nextInt(rng.nextBoolean() ? 8 : 400)), at = space.take(size);
                    var before = live.floorEntry(at);
                    var after = live.ceilingEntry(at);
                    assert at % unit == 0 && (before == null || before.getKey() + before.getValue() <= at);
                    assert after == null || at + size <= after.getKey();
                    live.put(at, size);
                    used += size;
                } else {
                    Long at = live.floorKey((long) (rng.nextDouble() * space.top()));
                    if (at == null) at = live.firstKey();
                    long size = live.remove(at);
                    space.free(at, size);
                    used -= size;
                }
                var last = live.lastEntry();
                assert space.used() == used && space.top() == (last == null ? 0 : last.getKey() + last.getValue());
            }
            while (!live.isEmpty()) {
                var entry = live.pollFirstEntry();
                space.free(entry.getKey(), entry.getValue());
            }
            assert space.top() == 0 && space.used() == 0 && space.take(unit) == 0;
        }
        System.out.println("Region streams and vertex space passed");
    }
}
