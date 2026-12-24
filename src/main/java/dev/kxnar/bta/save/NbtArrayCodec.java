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

/**
 * Reads and writes the arrays of a chunk in one piece. BTA's tags do so number by number.
 *
 * <p>Only for tags that belong to the chunk that this thread is loading or saving: {@link #read} and
 * {@link #write} say which stream that is, and {@code NbtArrayMixin} asks {@link #decode} and
 * {@link #encode} for every array.
 */
public final class NbtArrayCodec {
    private static final int BUFFER = 8192;
    private static final ThreadLocal<NbtArrayCodec> codecs = new ThreadLocal<>();

    private final byte[] bytes = new byte[BUFFER];
    private final ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    private final ShortBuffer shorts = buffer.asShortBuffer();
    private final DoubleBuffer doubles = buffer.asDoubleBuffer();
    /** The stream of the chunk. */
    private Object stream;
    /** While an array is in the buffer. */
    private boolean busy;

    private static NbtArrayCodec ofThisThread() {
        NbtArrayCodec codec = codecs.get();
        if (codec == null) codecs.set(codec = new NbtArrayCodec());
        return codec;
    }

    /** Like {@link NbtIo#read}. */
    public static CompoundTag read(DataInput input) throws IOException {
        NbtArrayCodec codec = ofThisThread();
        if (codec.stream != null) return NbtIo.read(input);
        codec.stream = input;
        try {
            return NbtIo.read(input);
        } finally {
            codec.stream = null;
        }
    }

    /** Like {@link NbtIo#write}. */
    public static void write(CompoundTag tag, DataOutput output) throws IOException {
        NbtArrayCodec codec = ofThisThread();
        if (codec.stream != null) {
            NbtIo.write(tag, output);
            return;
        }
        codec.stream = output;
        try {
            NbtIo.write(tag, output);
        } finally {
            codec.stream = null;
        }
    }

    /** Whether this has read the array. If not, the tag has to do so itself. */
    public static boolean decode(Object tag, DataInput input) throws IOException {
        var codec = codecs.get();
        if (codec == null || codec.stream != input || codec.busy) return false;
        return codec.readArray(tag, input);
    }

    /** Whether this has written the array. */
    public static boolean encode(Object tag, DataOutput output) throws IOException {
        var codec = codecs.get();
        if (codec == null || codec.stream != output || codec.busy) return false;
        return codec.writeArray(tag, output);
    }

    boolean readArray(Object tag, DataInput input) throws IOException {
        busy = true;
        try {
            if (tag.getClass() == ShortArrayTag.class) {
                var values = new short[input.readInt()];
                ((ShortArrayTag) tag).setValue(values);
                if (values.length <= shorts.capacity()) {
                    input.readFully(bytes, 0, values.length * Short.BYTES);
                    shorts.get(0, values);
                } else
                    readLarge(input, values.length * Short.BYTES)
                            .asShortBuffer()
                            .get(values);
            } else if (tag.getClass() == DoubleArrayTag.class) {
                var values = new double[input.readInt()];
                ((DoubleArrayTag) tag).setValue(values);
                if (values.length <= doubles.capacity()) {
                    input.readFully(bytes, 0, values.length * Double.BYTES);
                    doubles.get(0, values);
                } else
                    readLarge(input, values.length * Double.BYTES)
                            .asDoubleBuffer()
                            .get(values);
            } else return false;
            return true;
        } finally {
            busy = false;
        }
    }

    private static ByteBuffer readLarge(DataInput input, int size) throws IOException {
        byte[] bytes = new byte[size];
        input.readFully(bytes);
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    boolean writeArray(Object tag, DataOutput output) throws IOException {
        busy = true;
        try {
            if (tag.getClass() == ShortArrayTag.class) {
                short[] values = ((ShortArrayTag) tag).getValue();
                if (values.length > shorts.capacity()) return false;
                output.writeInt(values.length);
                shorts.put(0, values);
                output.write(bytes, 0, values.length * Short.BYTES);
            } else if (tag.getClass() == DoubleArrayTag.class) {
                double[] values = ((DoubleArrayTag) tag).getValue();
                if (values.length > doubles.capacity()) return false;
                output.writeInt(values.length);
                doubles.put(0, values);
                output.write(bytes, 0, values.length * Double.BYTES);
            } else return false;
            return true;
        } finally {
            busy = false;
        }
    }
}
