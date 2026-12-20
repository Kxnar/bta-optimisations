package dev.kxnar.bta;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.DeflaterOutputStream;

final class PipelineTests {
    static void run() throws Exception {
        var owner = Thread.currentThread();
        var random = new Random(31999);
        for (int n : new int[]{0, 1, 32767, 32768, 32769, 65536, 274157, 1024100}) {
            byte[] original = new byte[n];
            random.nextBytes(original);
            var expected = new ByteArrayOutputStream();
            try (var ref = new DeflaterOutputStream(expected)) { ref.write(original); }
            var target = new ByteArrayOutputStream() {
                int published;
                public void close() {
                    if (Thread.currentThread() != owner) throw new AssertionError("worker publication");
                    published++;
                }
            };
            var stream = new RegionPipeline(new RegionOutput(target));
            byte[] scratch = new byte[8193];
            try (var out = new DataOutputStream(stream)) {
                for (int j = 0; j < n; j += scratch.length) {
                    int length = Math.min(scratch.length, n-j);
                    System.arraycopy(original, j, scratch, 0, length);
                    out.write(scratch, 0, length);
                    Arrays.fill(scratch, (byte)0x74);
                    if ((j & 7) == 0) out.flush();
                }
                assert target.published == 0;
            }
            stream.close();
            assert target.published == 1;
            assert Arrays.equals(target.toByteArray(), expected.toByteArray());
        }

        var disk = new OutputStream() {
            boolean published;
            public void write(int b) throws IOException { throw new IOException("disk full"); }
            public void close() { published = true; }
        };
        byte[] page = new byte[196608];
        random.nextBytes(page);
        try (var out = new RegionPipeline(new RegionOutput(disk))) {
            out.write(page);
            out.flush();
            throw new AssertionError("swallowed compressor failure");
        } catch (IOException expected) {
            assert !disk.published;
        }
        System.out.println("Region ownership, overwrite, boundaries and failed publication passed");
    }
}
