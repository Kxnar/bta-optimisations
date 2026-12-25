package btaoptimisations.save;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Random;
import java.util.zip.DeflaterOutputStream;
import org.junit.jupiter.api.Test;

/** Compressing chunks with buffers that are used again. */
class RegionOutputTest {
    @Test
    void compressesLikeJava() throws IOException {
        var random = new Random(123);
        for (int n : new int[] {0, 1, 512, 8192, 123456, 300000, 63}) {
            byte[] input = new byte[n];
            random.nextBytes(input);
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
            assertArrayEquals(expected.toByteArray(), actual.toByteArray());
        }
    }

    @Test
    void reportsAFailure() throws IOException {
        var out = new RegionOutput(new OutputStream() {
            @Override
            public void write(int value) throws IOException {
                throw new IOException("simulated");
            }
        });
        out.write(42);
        assertEquals("simulated", assertThrows(IOException.class, out::close).getMessage());
    }
}
