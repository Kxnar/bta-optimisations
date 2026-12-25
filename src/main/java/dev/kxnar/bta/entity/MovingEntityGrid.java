package dev.kxnar.bta.entity;

import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.startup.Audit;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.entity.EntityItem;
import net.minecraft.core.entity.vehicle.EntityBoat;
import org.joml.primitives.AABBd;

/**
 * Finds the items or the boats of a chunk section that touch a box, without looking at all of them.
 *
 * <p>Each axis is divided into cells that are one block long. There are only 16 of them, and block 16 is in cell 0
 * again. For each cell there is a set of the entities whose boxes reach into it. An entity can only touch a box if it
 * shares a cell with it on every axis, so few are left to look at. The sets have one bit for each entity, by its
 * position in the list of the section. This is why the results come in BTA's order.
 */
public final class MovingEntityGrid {
    /** What {@code EntityGridMemberMixin} adds to items and boats. */
    public interface Member {
        /** From now on it tells the grid when it moves. False if it is in another one already. */
        boolean btaopt$attach(MovingEntityGrid grid, int index);

        void btaopt$detach(MovingEntityGrid grid);

        void btaopt$moving();

        void btaopt$moved();
    }

    private static final int FEWEST_BOATS = 8, FEWEST_ITEMS = 48, MOST_ENTITIES = 2048;
    /** For each of the three axes. */
    private static final int CELLS = 16;

    private static final int ALL_CELLS = (1 << CELLS) - 1;
    /** Further out the cells of a float are no longer exact. */
    private static final double FAR = 1 << 25;

    private final Thread owner = Thread.currentThread();
    /** The list of the section that this was made from, which must not change. */
    private final List<Entity> entities;
    /** The cells of each entity as a set of 48 bits: 16 for x, then 16 for y and 16 for z. */
    private final long[] cellsOf;
    /** How many longs a set of entities has. */
    private final int words;
    /** The set of entities in each of the 48 cells. First come the 48 cells for entities 0 to 63, and so on. */
    private final long[] inCell;
    /** Entities that are being moved right now, whose cells are not known. */
    private final long[] moving;
    /** Entities without a place in the grid, for searches that want all kinds. */
    private final long[] others;

    /** Something went wrong, so nobody may rely on it anymore. */
    private volatile boolean isBroken;

    /** Changes with every move into another cell. */
    private long version;

    // The last search that found no entity in the cells. Until something moves, the same goes for any part of them.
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
        return build(entities, EntityBoat.class, FEWEST_BOATS);
    }

    /** The same for items. This list can have other entities, too. */
    public static MovingEntityGrid ofItems(List<Entity> entities) {
        return build(entities, EntityItem.class, FEWEST_ITEMS);
    }

    private static MovingEntityGrid build(List<Entity> entities, Class<?> type, int fewest) {
        if (entities.getClass() != ArrayList.class || entities.size() < fewest || entities.size() > MOST_ENTITIES)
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
        int bits = ((1 << last - first + 1) - 1) << (first & CELLS - 1);
        // What is beyond cell 15 goes on at cell 0.
        return (bits | bits >>> CELLS) & ALL_CELLS;
    }

    /** All entities in at least one of these cells of an axis, as one long of the set. */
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

    /** Whether there is any entity in the cells, even if it does not touch the box. */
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
