package btaoptimisations.entity;

import btaoptimisations.pacing.TickSlicer;
import btaoptimisations.startup.Audit;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.entity.EntityItem;
import net.minecraft.core.entity.vehicle.EntityBoat;
import org.joml.primitives.AABBd;

/**
 * Finds the items or the boats of a chunk section that touch a box, without looking at all of them. Only for the thread that
 * made it. If any other thread uses it, it stops working for good, and {@link #find} returns false.
 *
 * <p>Each axis is divided into 16 cells, one for each block. After cell 15 comes cell 0 again, for boxes that reach out of
 * the section. Each cell has a set of the entities whose boxes reach into it. An entity can only touch a box if both reach
 * into a common cell on every axis, so a search only has to combine these sets, and few entities are left to look at.
 *
 * <p>A set is an array of longs with one bit for each entity: number 0 is the lowest bit of the first long, and number 64
 * the lowest bit of the second. The numbers are those in the list of the section, so the results have the same order as in
 * BTA. These lines appear again and again:
 *
 * <ul>
 *   <li>{@code set[i >>> 6] |= 1L << i} adds number i. {@code i >>> 6} is {@code i / 64}, and Java only uses the lowest six
 *       bits of i for the shift, which is {@code i % 64}. So 70 is bit 6 of the second long.
 *   <li>{@code Long.numberOfTrailingZeros(bits)} is the lowest number in a long, and {@code bits &= bits - 1} removes it.
 *       For example 0b1100 - 1 = 0b1011, and 0b1100 & 0b1011 = 0b1000. Together they go through a set without looking at
 *       the numbers that are not in it.
 * </ul>
 */
public final class MovingEntityGrid {
    /** What {@code EntityGridMemberMixin} adds to items and boats. */
    public interface Member {
        /** From now on the entity tells the grid when it moves. Returns false if it is in another grid already. */
        boolean btaopt$attach(MovingEntityGrid grid, int index);

        void btaopt$detach(MovingEntityGrid grid);

        void btaopt$moving();

        void btaopt$moved();
    }

    private static final int MIN_BOATS = 8, MIN_ITEMS = 48, MAX_ENTITIES = 2048;
    /** For each of the three axes. */
    private static final int CELLS = 16;
    /** A set of cells of one axis has a bit for each. This one has all of them. */
    private static final int ALL_CELLS = (1 << CELLS) - 1;
    /** Beyond this many blocks from the centre of the world, BTA's floats are too inexact for this. */
    private static final double FAR = 1 << 25;

    private final Thread owner = Thread.currentThread();
    /** The list of the section that this was made from, which must not change. */
    private final List<Entity> entities;
    /** For each entity, the cells that its box reaches into. 48 bits: the lowest 16 for x, then 16 for y and 16 for z. */
    private final long[] cellsOf;
    /** How many longs a set of entities has. */
    private final int words;
    /**
     * For each of the 48 cells, the set of entities in it. First come the 48 longs for the entities 0 to 63 (one for each
     * cell), then those for the entities 64 to 127, and so on.
     */
    private final long[] inCell;
    /** The set of entities that are being moved right now, so that nobody knows their cells. */
    private final long[] moving;
    /** The set of entities that are neither items nor boats. They are not in any cell, so every search looks at them. */
    private final long[] others;

    private volatile boolean isBroken;

    /** Changes with every move into another cell. */
    private long version;

    // The last search that found no entity in its cells. While version stays the same, there is nothing to find in any
    // subset of these cells either.
    private long emptyCells, emptyVersion = -1;
    private boolean emptyOnlyItems;

    private MovingEntityGrid(List<Entity> entities) {
        this.entities = entities;
        cellsOf = new long[entities.size()];
        words = (cellsOf.length + 63) / 64;
        moving = new long[words];
        others = new long[words];
        inCell = new long[words * 3 * CELLS];
    }

    /** Null if the list is too short to be worth it, or has something unexpected in it. */
    public static MovingEntityGrid ofBoats(List<Entity> entities) {
        return build(entities, EntityBoat.class, MIN_BOATS);
    }

    /** The same for items. This list can have other entities, too. */
    public static MovingEntityGrid ofItems(List<Entity> entities) {
        return build(entities, EntityItem.class, MIN_ITEMS);
    }

    private static MovingEntityGrid build(List<Entity> entities, Class<?> type, int fewest) {
        if (entities.getClass() != ArrayList.class || entities.size() < fewest || entities.size() > MAX_ENTITIES)
            return null;
        var grid = new MovingEntityGrid(entities);
        for (int i = 0; i < entities.size(); i++) {
            var entity = entities.get(i);
            boolean isOther = type == EntityItem.class && entity != null && !(entity instanceof EntityItem);
            if (isOther) {
                grid.others[i >>> 6] |= 1L << i;
            } else if (entity == null
                    || entity.getClass() != type
                    || !(entity instanceof Member member)
                    || !member.btaopt$attach(grid, i)) {
                grid.drop();
                return null;
            }
        }
        return grid;
    }

    /** Lets go of the entities. Call this before the list changes. */
    public void drop() {
        for (var entity : entities) if (entity instanceof Member member) member.btaopt$detach(this);
        isBroken = true;
    }

    // ---- From the entities.

    /** This entity starts to move. Until {@link #moved}, every search looks at it. */
    public void moving(int index) {
        if (!isOnOwnThread()) return;
        version++;
        moving[index >>> 6] |= 1L << index;
    }

    public void moved(int index, AABBd box) {
        if (!isOnOwnThread()) return;
        int word = index >>> 6;
        long bit = 1L << index;
        long cells = cellsIn(box), changed = cellsOf[index] ^ cells;
        if (changed != 0 || (moving[word] & bit) != 0) version++;
        // ^ gave the cells that differ, and ^= flips the bit of this entity in each: in where it was out, out where it
        // was in.
        for (; changed != 0; changed &= changed - 1) {
            inCell[word * 3 * CELLS + Long.numberOfTrailingZeros(changed)] ^= bit;
        }
        cellsOf[index] = cells;
        moving[word] &= ~bit;
    }

    private boolean isOnOwnThread() {
        if (TickSlicer.logicalThread() == owner) return true;
        isBroken = true;
        return false;
    }

    // ---- Cells.

    private static long cellsIn(AABBd box) {
        return cellsBetween(box.minX, box.maxX)
                | (long) cellsBetween(box.minY, box.maxY) << CELLS
                | (long) cellsBetween(box.minZ, box.maxZ) << 2 * CELLS;
    }

    /** The cells on one axis that a box reaches into, as a set of 16 bits. */
    static int cellsBetween(double low, double high) {
        if (!(low <= high && low >= -FAR && high <= FAR)) return ALL_CELLS;
        int first = (int) Math.floor(low), last = (int) Math.floor(high);
        if (last - first >= CELLS - 1) return ALL_CELLS;
        // A row of 1s, one for each block, starting at the cell of the first. For the blocks 14 to 17 that is
        // 0b1111 << 14, which has bits 14 to 17. The shift by 16 copies bits 16 and 17 to where they belong: 0 and 1.
        int bits = ((1 << last - first + 1) - 1) << (first & CELLS - 1);
        return (bits | bits >>> CELLS) & ALL_CELLS;
    }

    /** The entities in at least one of these cells of an axis. Only one long of the set, for 64 entities. */
    private long inAnyOf(long cells, int axis, int word) {
        long found = 0;
        int start = word * 3 * CELLS + axis * CELLS;
        for (int left = (int) (cells >>> axis * CELLS) & ALL_CELLS; left != 0; left &= left - 1) {
            found |= inCell[start + Integer.numberOfTrailingZeros(left)];
        }
        return found;
    }

    // ---- Searching.

    /**
     * Adds the entities that touch the box to the result.
     *
     * @param list has to be the one that this was made from
     * @param onlyItems whether to leave out everything but items
     * @param except is left out, or null
     * @return false if nothing was added, because BTA has to search
     */
    public boolean find(List<Entity> list, AABBd box, List<Entity> result, boolean onlyItems, Entity except) {
        if (isBroken || list != entities || list.size() != cellsOf.length || TickSlicer.logicalThread() != owner)
            return false;
        int before = result.size();
        long cells = cellsIn(box);
        boolean isKnownToBeEmpty = emptyVersion == version && emptyOnlyItems == onlyItems && (cells & ~emptyCells) == 0;
        if (!isKnownToBeEmpty && !search(box, cells, result, onlyItems, except)) {
            emptyCells = cells;
            emptyOnlyItems = onlyItems;
            emptyVersion = version;
        }
        if (Audit.ON) {
            var expected = new ArrayList<Entity>();
            for (var entity : entities) {
                if (entity != except && (!onlyItems || entity instanceof EntityItem) && entity.bb.intersectsAABB(box))
                    expected.add(entity);
            }
            Audit.check("entities near others", expected.equals(result.subList(before, result.size())));
        }
        return true;
    }

    /** Returns whether there is any entity in the cells, even if it does not touch the box. */
    private boolean search(AABBd box, long cells, List<Entity> result, boolean onlyItems, Entity except) {
        boolean hasAny = false;
        for (int word = 0; word < words; word++) {
            long near = inAnyOf(cells, 0, word) & inAnyOf(cells, 1, word) & inAnyOf(cells, 2, word);
            near |= moving[word];
            if (!onlyItems) near |= others[word];
            hasAny |= near != 0;
            for (; near != 0; near &= near - 1) {
                var entity = entities.get(word * 64 + Long.numberOfTrailingZeros(near));
                if (entity != except && entity.bb.intersectsAABB(box)) result.add(entity);
            }
        }
        return hasAny;
    }
}
