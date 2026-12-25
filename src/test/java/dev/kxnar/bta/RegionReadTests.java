package dev.kxnar.bta;

import dev.kxnar.bta.save.RegionInput;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

final class RegionReadTests {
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

    // Compare the exact prefix delivered before a failure as well as its type and message.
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

    static void run() throws IOException {
        Random rng = new Random(7113);
        for (int n : new int[] {0, 1, 511, 512, 8191, 8192, 163001, 262143, 262144, 262145, 1000000}) {
            byte[] input = new byte[n];
            rng.nextBytes(input);
            byte[] bytes = compress(input);
            try (var outer = open(bytes)) {
                var view = outer.chunk();
                if (n < 262144) assert view != outer;
                if (n > 262144) assert view == outer;
                try (var nested = open(compress(new byte[160000]))) {
                    assert Arrays.equals(nested.chunk().readAllBytes(), new byte[160000]);
                }
                assert Arrays.equals(view.readAllBytes(), input);
            }
            try (var api = open(bytes)) {
                assert Arrays.equals(api.readAllBytes(), input);
            }
        }
        byte[] input = new byte[17001];
        rng.nextBytes(input);
        byte[] bytes = compress(input);
        for (int p : new int[] {0, 1, 512, 8192, bytes.length - 4, bytes.length - 1}) {
            var broken = bytes.clone();
            broken[p] ^= (byte) 0x81;
            for (byte[] corrupt : List.of(broken, Arrays.copyOf(bytes, p))) {
                try (var candidate = open(corrupt);
                        var ref = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(corrupt)))) {
                    var view = candidate.chunk();
                    assert view == candidate;
                    assert trace(ref).equals(trace(view));
                }
            }
        }
        System.out.println("Bulk region reads, nested leases and exact corruption fallback passed");
    }
}
