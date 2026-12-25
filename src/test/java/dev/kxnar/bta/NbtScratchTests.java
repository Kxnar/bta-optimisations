package dev.kxnar.bta;

import com.mojang.nbt.tags.DoubleArrayTag;
import com.mojang.nbt.tags.ShortArrayTag;
import dev.kxnar.bta.save.NbtLightPages;
import dev.kxnar.bta.save.NbtScratch;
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

final class NbtScratchTests {
    private static byte[] stock(Object tag) throws Exception {
        var method = tag.getClass().getDeclaredMethod("write", DataOutput.class);
        method.setAccessible(true);
        var bytes = new ByteArrayOutputStream();
        method.invoke(tag, new DataOutputStream(bytes));
        return bytes.toByteArray();
    }

    static void run() throws Exception {
        byte[] raw = new byte[4096], sky = new byte[2048], block = new byte[2048];
        for (int group = 0; group < 32; group++) {
            for (int i = 0; i < 2048; i++) {
                int pair = group * 2048 + i;
                raw[i * 2] = (byte) pair;
                raw[i * 2 + 1] = (byte) (pair >>> 8);
            }
            NbtLightPages.separate(raw, sky, block);
            for (int i = 0; i < 2048; i++) {
                assert ((sky[i] & 15) << 4 | (block[i] & 15)) == (raw[2 * i] & 255);
                assert ((sky[i] & 240) | ((block[i] & 240) >>> 4)) == (raw[2 * i + 1] & 255);
            }
        }
        System.out.println("All 65,536 packed light pairs round-trip exactly");
        var scratch = new NbtScratch();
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
                byte[] expected = stock(tag);
                var bytes = new ByteArrayOutputStream();
                var out = new DataOutputStream(bytes);
                assert !NbtScratch.encode(tag, out);
                boolean used = scratch.writeArray(tag, out);
                assert used == (expected.length <= 8196);
                assert used ? Arrays.equals(expected, bytes.toByteArray()) : bytes.size() == 0;
                Object fresh = tag.getClass().getConstructor().newInstance();
                var input = new DataInputStream(new ByteArrayInputStream(expected));
                assert !NbtScratch.decode(fresh, input);
                assert scratch.readArray(fresh, input) && input.read() == -1;
                assert Arrays.equals(expected, stock(fresh));
                retained.add(fresh);
                copies.add(expected);
                try {
                    scratch.readArray(
                            tag, new DataInputStream(new ByteArrayInputStream(expected, 0, expected.length - 1)));
                    throw new AssertionError("truncated array");
                } catch (EOFException ok) {
                }
                try {
                    scratch.readArray(tag, new DataInputStream(new ByteArrayInputStream(new byte[] {-1, -1, -1, -1})));
                    throw new AssertionError("negative size");
                } catch (NegativeArraySizeException ok) {
                }
            }
        }
        for (int i = 0; i < copies.size(); i++) assert Arrays.equals(copies.get(i), stock(retained.get(i)));
        System.out.println("Region array scratch matched stock NBT and retained distinct tags");
    }
}
