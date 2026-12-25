package dev.kxnar.bta.mesh;

/** Sections by their slot, in an order that matters. */
public final class SlotList {
    /** Only the first {@link #count} are valid. */
    public int[] slots = new int[0];

    public int count;

    void setCapacity(int capacity) {
        slots = new int[capacity];
        count = 0;
    }

    void add(int slot) {
        slots[count++] = slot;
    }
}
