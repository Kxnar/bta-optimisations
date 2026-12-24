package dev.kxnar.bta;

import dev.kxnar.bta.save.ChunkSaveBatch;
import dev.kxnar.bta.save.CompressedChunkPage;
import dev.kxnar.bta.save.RegionOutput;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.zip.DeflaterOutputStream;

final class CompressionPageTests {
    static void run() throws Exception {
        for (int open = 0; open <= 256; open++)
            for (int extra = 1; extra <= 3; extra++) {
                boolean flush = false;
                for (int i = 0; i < extra; i++) if (open + i >= 256) flush = true;
                assert ChunkSaveBatch.space(open, extra) != flush;
            }
        Thread owner = Thread.currentThread();
        Random rng = new Random(7265);
        List<Integer> commits = new ArrayList<>();
        List<CompressedChunkPage> pages = new ArrayList<>();
        List<ByteArrayOutputStream> targets = new ArrayList<>(), expected = new ArrayList<>();
        for (int size : new int[] {0, 1, 2, 8191, 8192, 8193, 294911, 294912, 294913, 735707}) {
            byte[] input = new byte[size];
            rng.nextBytes(input);
            var stock = new ByteArrayOutputStream();
            try (var z = new DeflaterOutputStream(stock)) {
                z.write(input);
            }
            expected.add(stock);
            int slot = pages.size();
            var sink = new ByteArrayOutputStream() {
                @Override
                public void close() {
                    if (Thread.currentThread() != owner) throw new AssertionError("worker committed");
                    commits.add(slot);
                }
            };
            var page = new CompressedChunkPage(new RegionOutput(sink), new byte[288 * 1024]);
            if (size > 0) page.write(input[0]);
            if (size > 1) page.write(input, 1, size - 1);
            Arrays.fill(input, (byte) 0);
            page.close();
            page.close();
            try {
                page.write(1);
                throw new AssertionError("write-after-close");
            } catch (IOException ok) {
            }
            assert commits.isEmpty();
            targets.add(sink);
            pages.add(page);
        }
        for (int i = 0; i < pages.size(); i++) {
            pages.get(i).complete(true);
            assert commits.size() == i + 1 && commits.get(i) == i;
            assert Arrays.equals(expected.get(i).toByteArray(), targets.get(i).toByteArray());
        }
        var broken = new OutputStream() {
            boolean committed;

            @Override
            public void write(int value) throws IOException {
                throw new IOException("failed memory sink");
            }

            @Override
            public void close() {
                committed = true;
            }
        };
        var bad = new CompressedChunkPage(new RegionOutput(broken), new byte[1024]);
        bad.write(42);
        try {
            bad.close();
            bad.complete(true);
            throw new AssertionError("lost compression failure");
        } catch (IOException expectedFailure) {
            assert !broken.committed;
        }
        var incomplete = new CompressedChunkPage(new RegionOutput(broken), new byte[12]);
        incomplete.write(42);
        incomplete.complete(false);
        assert !broken.committed;
        System.out.println(
                "Ordered close, exact bytes, saturation, oversized pages and interrupted serialization passed");
    }
}
