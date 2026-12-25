package btaoptimisations.mesh;

/** A growing list of slots without the overhead of {@code List<Integer>}. The order matters. */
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
