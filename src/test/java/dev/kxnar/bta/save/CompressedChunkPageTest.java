package dev.kxnar.bta.save;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.zip.DeflaterOutputStream;
import org.junit.jupiter.api.Test;

/** Workers compress chunks, and the thread that saves writes them in order. */
class CompressedChunkPageTest {
    @Test
    void writesWhatJavaWouldInOrder() throws Exception {
        Thread owner = Thread.currentThread();
        Random random = new Random(7265);
        List<Integer> commits = new ArrayList<>();
        List<CompressedChunkPage> pages = new ArrayList<>();
        List<ByteArrayOutputStream> targets = new ArrayList<>(), expected = new ArrayList<>();
        for (int size : new int[] {0, 1, 2, 8191, 8192, 8193, 294911, 294912, 294913, 735707}) {
            byte[] input = new byte[size];
            random.nextBytes(input);
            var original = new ByteArrayOutputStream();
            try (var z = new DeflaterOutputStream(original)) {
                z.write(input);
            }
            expected.add(original);
            int slot = pages.size();
            var sink = new ByteArrayOutputStream() {
                @Override
                public void close() {
                    if (Thread.currentThread() != owner) fail("worker committed");
                    commits.add(slot);
                }
            };
            var page = new CompressedChunkPage(new RegionOutput(sink), new byte[288 * 1024]);
            if (size > 0) page.write(input[0]);
            if (size > 1) page.write(input, 1, size - 1);
            Arrays.fill(input, (byte) 0);
            page.close();
            page.close();
            assertThrows(IOException.class, () -> page.write(1), "written after closing");
            assertTrue(commits.isEmpty());
            targets.add(sink);
            pages.add(page);
        }
        for (int i = 0; i < pages.size(); i++) {
            pages.get(i).complete(true);
            assertTrue(commits.size() == i + 1 && commits.get(i) == i);
            assertArrayEquals(expected.get(i).toByteArray(), targets.get(i).toByteArray());
        }
    }

    /** A file that cannot be written to. */
    private static final class BrokenFile extends OutputStream {
        boolean committed;

        @Override
        public void write(int value) throws IOException {
            throw new IOException("simulated");
        }

        @Override
        public void close() {
            committed = true;
        }
    }

    @Test
    void aFailedWriteIsNotCommitted() throws Exception {
        var file = new BrokenFile();
        var page = new CompressedChunkPage(new RegionOutput(file), new byte[1024]);
        page.write(42);
        assertThrows(IOException.class, () -> {
            page.close();
            page.complete(true);
        });
        assertFalse(file.committed);
    }

    @Test
    void anUnfinishedChunkIsNotCommitted() throws Exception {
        var file = new BrokenFile();
        var page = new CompressedChunkPage(new RegionOutput(file), new byte[12]);
        page.write(42);
        page.complete(false);
        assertFalse(file.committed);
    }
}
