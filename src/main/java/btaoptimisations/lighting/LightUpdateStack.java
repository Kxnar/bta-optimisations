package btaoptimisations.lighting;

import java.util.AbstractList;
import java.util.Arrays;
import java.util.Objects;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.World;
import net.minecraft.core.world.lighting.LightingEngineLegacy;

/**
 * The boxes of blocks whose light has to be updated.
 *
 * <p>There can be hundreds of thousands. BTA only ever changes the newest twelve, by merging new boxes into them, so those
 * stay objects. Older ones are packed into two longs each, and become objects again when their turn comes.
 *
 * <p>The outer class is a fucking disguise. BTA's {@code LightUpdate} is only visible to subclasses of its lighting engine,
 * so this pretends to be one, and nobody ever makes an instance.
 */
public abstract class LightUpdateStack extends LightingEngineLegacy {
    /** A new box may be merged with this many of the newest ones. */
    public static final int MERGE_WINDOW = 12;

    private LightUpdateStack(World world) {
        super(world);
    }

    /**
     * Puts a position into the lower 63 bits of a long.
     *
     * <pre>
     *   bit 63   62 ... 52   51 ... 26   25 ... 0
     *   (free)       y           z          x
     * </pre>
     *
     * To unpack one, shift left until its highest bit is the sign bit, and then right to the bottom. {@code >>} copies the
     * sign, so negative numbers come out negative.
     */
    public static long pack(int x, int y, int z) {
        return (x & LOWEST_26_BITS) | ((z & LOWEST_26_BITS) << 26) | ((y & LOWEST_11_BITS) << 52);
    }

    private static final long LOWEST_26_BITS = (1L << 26) - 1, LOWEST_11_BITS = (1L << 11) - 1;

    public static int x(long packed) {
        return (int) (packed << 38 >> 38);
    }

    public static int y(long packed) {
        return (int) (packed << 1 >> 53);
    }

    public static int z(long packed) {
        return (int) (packed << 12 >> 38);
    }

    public static final class Stack extends AbstractList<LightUpdate> {
        /** The free bit of the lower corner. It says that the box is for sky light. */
        private static final long SKY = Long.MIN_VALUE;

        private int size, peak;
        /** The box at each index, or null for one that is packed. */
        private LightUpdate[] boxes = new LightUpdate[64];
        /** Two for each packed box: the lowest and the highest corner. */
        private long[] corners = new long[128];

        /** Objects to use again. There is a list per light layer, because the layer of a box is final. */
        private final LightUpdate[][] free = new LightUpdate[2][256];

        private final int[] freeCount = new int[2];

        /** The highest size so far. */
        int peak() {
            return peak;
        }

        @Override
        public int size() {
            return size;
        }

        void push(LightLayer layer, int x, int y, int z, int highX, int highY, int highZ) {
            add(newBox(layer, x, y, z, highX, highY, highZ));
        }

        @Override
        public boolean add(LightUpdate box) {
            if (size == boxes.length) {
                boxes = Arrays.copyOf(boxes, size * 2);
                corners = Arrays.copyOf(corners, size * 4);
            }
            if (size >= MERGE_WINDOW) packBox(size - MERGE_WINDOW);
            boxes[size++] = box;
            peak = Math.max(size, peak);
            modCount++;
            return true;
        }

        @Override
        public LightUpdate get(int index) {
            Objects.checkIndex(index, size);
            if (boxes[index] != null) return boxes[index];
            long low = corners[2 * index], high = corners[2 * index + 1];
            LightLayer layer = (low & SKY) != 0 ? LightLayer.Sky : LightLayer.Block;
            return boxes[index] = newBox(layer, x(low), y(low), z(low), x(high), y(high), z(high));
        }

        @Override
        public LightUpdate remove(int index) {
            LightUpdate box = get(index);
            removeRange(index, index + 1);
            return box;
        }

        @Override
        protected void removeRange(int from, int to) {
            Objects.checkFromToIndex(from, to, size);
            if (size != to) {
                System.arraycopy(corners, 2 * to, corners, 2 * from, 2 * (size - to));
                System.arraycopy(boxes, to, boxes, from, size - to);
            }
            int newSize = size - (to - from);
            Arrays.fill(boxes, newSize, size, null);
            size = newSize;
            modCount++;
        }

        private void packBox(int index) {
            LightUpdate box = boxes[index];
            if (box == null || box.getClass() != LightUpdate.class || box.layer == null) return;
            long low = pack(box.minX, box.minY, box.minZ), high = pack(box.maxX, box.maxY, box.maxZ);
            // Positions far outside the world do not fit into the bits. Such a box stays an object.
            if (x(low) != box.minX
                    || y(low) != box.minY
                    || z(low) != box.minZ
                    || x(high) != box.maxX
                    || y(high) != box.maxY
                    || z(high) != box.maxZ) return;
            corners[2 * index] = low | (box.layer == LightLayer.Sky ? SKY : 0);
            corners[2 * index + 1] = high;
            boxes[index] = null;
            recycle(box);
        }

        /** Only for a box that nobody uses any more. */
        void recycle(LightUpdate box) {
            if (box.layer == null || box.getClass() != LightUpdate.class) return;
            int layer = box.layer.ordinal();
            if (freeCount[layer] < free[layer].length) free[layer][freeCount[layer]++] = box;
        }

        private LightUpdate newBox(LightLayer layer, int x, int y, int z, int highX, int highY, int highZ) {
            if (layer == null || freeCount[layer.ordinal()] == 0)
                return new LightUpdate(layer, x, y, z, highX, highY, highZ);
            LightUpdate[] boxes = free[layer.ordinal()];
            int last = --freeCount[layer.ordinal()];
            LightUpdate box = boxes[last];
            boxes[last] = null;
            box.minX = x;
            box.minY = y;
            box.minZ = z;
            box.maxX = highX;
            box.maxY = highY;
            box.maxZ = highZ;
            return box;
        }
    }
}
