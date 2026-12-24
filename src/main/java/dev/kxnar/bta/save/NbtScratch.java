package dev.kxnar.bta.save;

import com.mojang.nbt.NbtIo;
import com.mojang.nbt.tags.CompoundTag;
import com.mojang.nbt.tags.DoubleArrayTag;
import com.mojang.nbt.tags.ShortArrayTag;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.ShortBuffer;

/** Reusable conversion buffers only for the region loader's private streams. */
public final class NbtScratch {
    private static final ThreadLocal<NbtScratch> LOCAL = new ThreadLocal<>();
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private final byte[] bytes = new byte[8192];
    private final ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    private final ShortBuffer shorts = buffer.asShortBuffer();
    private final DoubleBuffer doubles = buffer.asDoubleBuffer();
    private Object channel;
    private boolean busy;
    private int reads, writes;

    private static NbtScratch local() {
        NbtScratch state = LOCAL.get();
        if (state == null) LOCAL.set(state = new NbtScratch());
        return state;
    }

    public static CompoundTag read(DataInput input) throws IOException {
        NbtScratch state = local();
        if (state.channel != null) return NbtIo.read(input);
        state.channel = input;
        try {
            return NbtIo.read(input);
        } finally {
            state.channel = null;
        }
    }

    public static void write(CompoundTag tag, DataOutput output) throws IOException {
        NbtScratch state = local();
        if (state.channel != null) {
            NbtIo.write(tag, output);
            return;
        }
        state.channel = output;
        try {
            NbtIo.write(tag, output);
        } finally {
            state.channel = null;
        }
    }

    public static boolean decode(Object tag, DataInput input) throws IOException {
        var state = LOCAL.get();
        if (state == null || state.channel != input || state.busy) return false;
        return state.readArray(tag, input);
    }

    public static boolean encode(Object tag, DataOutput output) throws IOException {
        var state = LOCAL.get();
        if (state == null || state.channel != output || state.busy) return false;
        return state.writeArray(tag, output);
    }

    public boolean readArray(Object tag, DataInput input) throws IOException {
        if (tag.getClass() != ShortArrayTag.class && tag.getClass() != DoubleArrayTag.class) return false;
        busy = true;
        try {
            int count = input.readInt();
            if (tag instanceof ShortArrayTag entry) {
                short[] values = new short[count];
                entry.setValue(values);
                if (count > shorts.capacity()) {
                    byte[] extra = new byte[count * 2];
                    input.readFully(extra);
                    ByteBuffer.wrap(extra)
                            .order(ByteOrder.LITTLE_ENDIAN)
                            .asShortBuffer()
                            .get(values);
                } else {
                    input.readFully(bytes, 0, count * 2);
                    shorts.get(0, values);
                }
            } else {
                double[] values = new double[count];
                ((DoubleArrayTag) tag).setValue(values);
                if (count > doubles.capacity()) {
                    byte[] extra = new byte[count * 8];
                    input.readFully(extra);
                    ByteBuffer.wrap(extra)
                            .order(ByteOrder.LITTLE_ENDIAN)
                            .asDoubleBuffer()
                            .get(values);
                } else {
                    input.readFully(bytes, 0, count * 8);
                    doubles.get(0, values);
                }
            }
            if (AUDIT && ++reads == 64) System.out.println("AUDIT region array reads=64");
            return true;
        } finally {
            busy = false;
        }
    }

    public boolean writeArray(Object tag, DataOutput output) throws IOException {
        busy = true;
        try {
            if (tag.getClass() == ShortArrayTag.class) {
                short[] values = ((ShortArrayTag) tag).getValue();
                if (values.length > shorts.capacity()) return false;
                output.writeInt(values.length);
                shorts.put(0, values);
                output.write(bytes, 0, values.length * 2);
            } else if (tag.getClass() == DoubleArrayTag.class) {
                double[] values = ((DoubleArrayTag) tag).getValue();
                if (values.length > doubles.capacity()) return false;
                output.writeInt(values.length);
                doubles.put(0, values);
                output.write(bytes, 0, values.length * 8);
            } else return false;
            if (AUDIT && ++writes == 64) System.out.println("AUDIT region array writes=64");
            return true;
        } finally {
            busy = false;
        }
    }
}
