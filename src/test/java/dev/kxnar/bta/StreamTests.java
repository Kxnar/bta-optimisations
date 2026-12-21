package dev.kxnar.bta;

import java.io.*;
import java.util.*;
import java.util.zip.DeflaterOutputStream;

final class StreamTests {
    static void run() throws IOException {
        var rng = new Random(123);
        for (int n : new int[]{0,1,512,8192,123456,300000,63}) {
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
                public void write(int value) throws IOException { throw new IOException("simulated"); }
            })) {
                out.write(42);
            } catch (IOException expectedFailure) {
                assert "simulated".equals(expectedFailure.getMessage());
            }
        }
        // Staging cannot omit one differing height, or trust stale input.
        for (int n=0;n<4096;n++) {
            short[] surface=new short[256];
            Arrays.fill(surface,(short)(n%256));
            for (int k=0;k<n%257;k++) surface[rng.nextInt(256)]=(short)rng.nextInt(256);
            var plan=new ColumnStage(surface);
            assert plan.matches(surface);
            for (int x=1;x<15;x++) for (int z=1;z<15;z++) {
                int i=x+16*z;
                boolean edge=surface[i]!=surface[i+1] || surface[i]!=surface[i-1] ||
                        surface[i]!=surface[i+16] || surface[i]!=surface[i-16];
                assert edge==((plan.rows(x)&(1<<z))!=0);
            }
            surface[rng.nextInt(256)]++;
            assert !plan.matches(surface);
        }
        var gaps = new GapIndex();
        var live = new TreeMap<Long,Long>();
        for (int test = 0; test < 100000; test++) {
            long start = 64L * rng.nextInt(256);
            int length = rng.nextInt(64) + 1;
            if (rng.nextBoolean()) {
                live.put(start, (long)length);
                gaps.change(start, 16, start + 16 + length);
            } else {
                live.remove(start);
                gaps.forget(start);
            }
            long wanted = -1;
            for (var e : live.entrySet()) if (e.getValue() > length) { wanted = e.getKey(); break; }
            assert wanted == gaps.firstFit(length);
        }
    }
}
