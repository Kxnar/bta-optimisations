package dev.kxnar.bta.lighting;

import java.util.AbstractList;
import java.util.Arrays;
import java.util.Objects;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.World;
import net.minecraft.core.world.lighting.LightingEngineLegacy;

/**
 * Holds the boxes of blocks whose light has to be updated.
 *
 * There can be hundreds of thousands. BTA only ever changes the newest twelve, by merging new boxes
 * into them. Those stay objects here. All older ones are packed into two numbers each, and become an
 * object again when they get back among the newest.
 *
 * The outer class only exists because BTA's {@code LightUpdate} can be seen by subclasses of its
 * lighting engine alone.
 */
public abstract class LightUpdateStack extends LightingEngineLegacy {
    /** A new box may be merged with this many of the newest ones. */
    public static final int MERGE_WINDOW = 12;

    private LightUpdateStack(World world) {
        super(world);
    }

    // A position takes 63 bits: x in the lowest 26, z in the next 26, y in the 11 above.

    public static long pack(int x, int y, int z) {
        return (x & 0x3ffffffL) | ((z & 0x3ffffffL) << 26) | ((y & 2047L) << 52);
    }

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
        /** The free bit of the first position, which says that the box is for sky light. */
        private static final long SKY = Long.MIN_VALUE;

        private int size, peak;
        /** The box at each index, or null for one that is packed. */
        private LightUpdate[] boxes = new LightUpdate[64];
        /** Two positions for each packed box: its lowest and highest corner. */
        private long[] corners = new long[128];

        /** Objects to use again, for each light layer because a box cannot change its own. */
        private final LightUpdate[][] free = new LightUpdate[2][256];

        private final int[] freeCount = new int[2];

        /** The most boxes there have been at once. */
        int peak() {
            return peak;
        }

        @Override
        public int size() {
            return size;
        }

        void push(LightLayer layer, int x, int y, int z, int x1, int y1, int z1) {
            add(newBox(layer, x, y, z, x1, y1, z1));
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
            // Far outside the world a position does not fit. Such a box stays an object.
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

        /** Takes back a box that has been removed and that nobody uses any more. */
        void recycle(LightUpdate box) {
            if (box.layer == null || box.getClass() != LightUpdate.class) return;
            int layer = box.layer.ordinal();
            if (freeCount[layer] < free[layer].length) free[layer][freeCount[layer]++] = box;
        }

        private LightUpdate newBox(LightLayer layer, int x, int y, int z, int x1, int y1, int z1) {
            if (layer == null || freeCount[layer.ordinal()] == 0) return new LightUpdate(layer, x, y, z, x1, y1, z1);
            LightUpdate[] boxes = free[layer.ordinal()];
            int last = --freeCount[layer.ordinal()];
            LightUpdate box = boxes[last];
            boxes[last] = null;
            box.minX = x;
            box.minY = y;
            box.minZ = z;
            box.maxX = x1;
            box.maxY = y1;
            box.maxZ = z1;
            return box;
        }
    }
}
