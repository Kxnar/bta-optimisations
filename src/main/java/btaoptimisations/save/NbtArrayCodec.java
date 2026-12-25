package btaoptimisations.save;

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
 * Reads and writes the arrays of a chunk in one piece. BTA's tags do it number by number.
 *
 * <p>It only does that for tags that go through {@link #read} and {@link #write}. While these run, {@code NbtArrayMixin}
 * calls {@link #decode} and {@link #encode} for every array. Each thread has its own.
 */
public final class NbtArrayCodec {
    private static final int BUFFER = 8192;
    private static final ThreadLocal<NbtArrayCodec> codecs = new ThreadLocal<>();

    private final byte[] bytes = new byte[BUFFER];
    private final ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    private final ShortBuffer shorts = buffer.asShortBuffer();
    private final DoubleBuffer doubles = buffer.asDoubleBuffer();
    /** What {@link #read} or {@link #write} is working on, or null. */
    private Object stream;
    /** Whether an array is in the buffer. */
    private boolean isBusy;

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

    /** Reads the array of this tag. Returns false and reads nothing if BTA has to do it. */
    public static boolean decode(Object tag, DataInput input) throws IOException {
        var codec = codecs.get();
        if (codec == null || codec.stream != input || codec.isBusy) return false;
        return codec.readArray(tag, input);
    }

    /** Writes the array of this tag. Returns false and writes nothing if BTA has to do it. */
    public static boolean encode(Object tag, DataOutput output) throws IOException {
        var codec = codecs.get();
        if (codec == null || codec.stream != output || codec.isBusy) return false;
        return codec.writeArray(tag, output);
    }

    boolean readArray(Object tag, DataInput input) throws IOException {
        isBusy = true;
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
            isBusy = false;
        }
    }

    private static ByteBuffer readLarge(DataInput input, int size) throws IOException {
        byte[] bytes = new byte[size];
        input.readFully(bytes);
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    boolean writeArray(Object tag, DataOutput output) throws IOException {
        isBusy = true;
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
            isBusy = false;
        }
    }
}
