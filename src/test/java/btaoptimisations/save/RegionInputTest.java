package btaoptimisations.save;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import org.junit.jupiter.api.Test;

/** Reading compressed chunks in one go. */
class RegionInputTest {
    private static byte[] compress(byte[] input) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var stream = new DeflaterOutputStream(bytes)) {
            stream.write(input);
        }
        return bytes.toByteArray();
    }

    private static RegionInput.Source open(byte[] bytes) {
        return new RegionInput.Source(new RegionInput(new ByteArrayInputStream(bytes)));
    }

    /** What can be read before a failure, and the failure itself. */
    private static String trace(DataInputStream source) {
        int count = 0, hash = 1;
        try {
            for (int value; (value = source.read()) >= 0; ) {
                hash = hash * 31 + value;
                count++;
            }
            return count + "/" + hash;
        } catch (IOException ex) {
            return count + "/" + hash + "/" + ex;
        }
    }

    @Test
    void readsChunksOfAnySize() throws IOException {
        Random random = new Random(7113);
        for (int n : new int[] {0, 1, 511, 512, 8191, 8192, 163001, 262143, 262144, 262145, 1000000}) {
            byte[] input = new byte[n];
            random.nextBytes(input);
            byte[] bytes = compress(input);
            try (var outer = open(bytes)) {
                var view = outer.content();
                if (n < 262144) assertTrue(view != outer);
                if (n > 262144) assertTrue(view == outer);
                try (var nested = open(compress(new byte[160000]))) {
                    assertArrayEquals(nested.content().readAllBytes(), new byte[160000]);
                }
                assertArrayEquals(view.readAllBytes(), input);
            }
            try (var api = open(bytes)) {
                assertArrayEquals(api.readAllBytes(), input);
            }
        }
    }

    @Test
    void damagedDataFailsLikeJava() throws IOException {
        Random random = new Random(7113);
        byte[] input = new byte[17001];
        random.nextBytes(input);
        byte[] bytes = compress(input);
        for (int p : new int[] {0, 1, 512, 8192, bytes.length - 4, bytes.length - 1}) {
            var broken = bytes.clone();
            broken[p] ^= (byte) 0x81;
            for (byte[] corrupt : List.of(broken, Arrays.copyOf(bytes, p))) {
                try (var candidate = open(corrupt);
                        var ref = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(corrupt)))) {
                    var view = candidate.content();
                    assertTrue(view == candidate);
                    assertTrue(trace(ref).equals(trace(view)));
                }
            }
        }
    }
}
