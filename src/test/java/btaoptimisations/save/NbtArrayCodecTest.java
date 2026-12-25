package btaoptimisations.save;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.nbt.tags.DoubleArrayTag;
import com.mojang.nbt.tags.ShortArrayTag;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Large arrays in a save, read and written in one go, against BTA's one by one. */
class NbtArrayCodecTest {
    private static byte[] writtenByBta(Object tag) throws Exception {
        var method = tag.getClass().getDeclaredMethod("write", DataOutput.class);
        method.setAccessible(true);
        var bytes = new ByteArrayOutputStream();
        method.invoke(tag, new DataOutputStream(bytes));
        return bytes.toByteArray();
    }

    @Test
    void readsAndWritesLikeBta() throws Exception {
        var codec = new NbtArrayCodec();
        var random = new Random(25151);
        var retained = new ArrayList<Object>();
        var copies = new ArrayList<byte[]>();
        for (int n : new int[] {0, 1, 256, 1024, 1025, 4096, 4097}) {
            short[] shorts = new short[n];
            double[] doubles = new double[n];
            for (int i = 0; i < n; i++) {
                shorts[i] = (short) random.nextInt();
                doubles[i] = switch (i % 11) {
                    case 0 -> Double.longBitsToDouble(0x7ff8000000001234L);
                    case 1 -> -0.0;
                    case 2 -> Double.NEGATIVE_INFINITY;
                    case 3 -> Double.POSITIVE_INFINITY;
                    default -> Double.longBitsToDouble(random.nextLong());
                };
            }
            for (Object tag : List.of(new ShortArrayTag(shorts), new DoubleArrayTag(doubles))) {
                byte[] expected = writtenByBta(tag);
                var bytes = new ByteArrayOutputStream();
                var out = new DataOutputStream(bytes);
                assertFalse(NbtArrayCodec.encode(tag, out));
                boolean used = codec.writeArray(tag, out);
                assertTrue(used == (expected.length <= 8196));
                assertTrue(used ? Arrays.equals(expected, bytes.toByteArray()) : bytes.size() == 0);
                Object fresh = tag.getClass().getConstructor().newInstance();
                var input = new DataInputStream(new ByteArrayInputStream(expected));
                assertFalse(NbtArrayCodec.decode(fresh, input));
                assertTrue(codec.readArray(fresh, input) && input.read() == -1);
                assertArrayEquals(expected, writtenByBta(fresh));
                retained.add(fresh);
                copies.add(expected);
                assertThrows(
                        EOFException.class,
                        () -> codec.readArray(
                                tag, new DataInputStream(new ByteArrayInputStream(expected, 0, expected.length - 1))),
                        "truncated array");
                assertThrows(
                        NegativeArraySizeException.class,
                        () -> codec.readArray(
                                tag, new DataInputStream(new ByteArrayInputStream(new byte[] {-1, -1, -1, -1}))),
                        "negative size");
            }
        }
        for (int i = 0; i < copies.size(); i++) assertArrayEquals(copies.get(i), writtenByBta(retained.get(i)));
    }
}
