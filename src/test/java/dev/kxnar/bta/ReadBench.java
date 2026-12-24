package dev.kxnar.bta;

import com.mojang.nbt.NbtIo;
import com.mojang.nbt.tags.CompoundTag;
import dev.kxnar.bta.save.RegionInput;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.zip.InflaterInputStream;

public final class ReadBench {
    private static volatile CompoundTag sink;

    private static CompoundTag decode(byte[] bytes, boolean fast) throws IOException {
        var raw = new ByteArrayInputStream(bytes);
        if (fast) {
            try (var section = new RegionInput.Source(new RegionInput(raw))) {
                return NbtIo.read(section.chunk());
            }
        }
        try (var stream = new DataInputStream(new InflaterInputStream(raw))) {
            return NbtIo.read(stream);
        }
    }

    private static byte[] encode(CompoundTag tag) throws IOException {
        var buffer = new ByteArrayOutputStream();
        NbtIo.write(tag, new DataOutputStream(buffer));
        return buffer.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        var chunks = new ArrayList<byte[]>();
        var incoming = new DataInputStream(new BufferedInputStream(System.in));
        for (; ; ) {
            int length;
            try {
                length = incoming.readInt();
            } catch (EOFException done) {
                break;
            }
            if (length <= 0 || length > 1048576) throw new IOException("Invalid length");
            byte[] bytes = new byte[length];
            incoming.readFully(bytes);
            if (!Arrays.equals(encode(decode(bytes, false)), encode(decode(bytes, true))))
                throw new AssertionError("NBT drift at " + chunks.size());
            chunks.add(bytes);
        }
        if (chunks.isEmpty()) throw new AssertionError("No saved chunks");
        System.out.println("variant,chunks,decode_ms");
        for (char variant : "ABABBAABBAAB".toCharArray()) {
            long start = System.nanoTime();
            for (var bytes : chunks) sink = decode(bytes, variant == 'B');
            long end = System.nanoTime();
            System.out.printf(Locale.ROOT, "%c,%d,%.4f%n", variant, chunks.size(), (end - start) * 1e-6);
        }
    }
}
