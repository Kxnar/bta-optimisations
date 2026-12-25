package dev.kxnar.bta.entity;

import dev.kxnar.bta.pacing.TickSlicer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.entity.EntityItem;
import net.minecraft.core.entity.vehicle.EntityBoat;
import org.joml.primitives.AABBd;

/**
 * One-block cells on each axis, addressed modulo 16 blocks. Aliases add candidates
 * but never remove them. Set bit positions are the original section list indexes.
 */
public final class MovingEntityGrid {
    public interface Member {
        boolean btaopt$attach(MovingEntityGrid grid, int index);

        void btaopt$detach(MovingEntityGrid grid);

        void btaopt$moving();

        void btaopt$moved();
    }

    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private final long[] masks;
    private final long[] axes, moving, others;
    private final List<Entity> source;
    private final Thread owner = Thread.currentThread();
    private volatile boolean escaped;
    private int checks, mixed;
    private long emptyMask;
    private long revision, emptyRevision = -1;
    private boolean emptyItemsOnly;

    private MovingEntityGrid(List<Entity> entities) {
        source = entities;
        masks = new long[entities.size()];
        moving = new long[(masks.length + 63) / 64];
        axes = new long[moving.length * 48];
        others = new long[moving.length];
    }

    public static MovingEntityGrid build(List<Entity> entities) {
        return build(entities, false);
    }

    public static MovingEntityGrid build(List<Entity> entities, boolean boats) {
        if (entities.getClass() != ArrayList.class || entities.size() < (boats ? 8 : 48) || entities.size() > 2048)
            return null;
        var grid = new MovingEntityGrid(entities);
        for (int i = 0; i < entities.size(); ++i) {
            Entity entity = entities.get(i);
            if (!boats && entity != null && !(entity instanceof EntityItem)) {
                grid.others[i >>> 6] |= 1L << i;
                continue;
            }
            if (entity == null
                    || entity.getClass() != (boats ? EntityBoat.class : EntityItem.class)
                    || !(entity instanceof Member member)
                    || !member.btaopt$attach(grid, i)) {
                grid.drop();
                return null;
            }
        }
        return grid;
    }

    public void drop() {
        for (int i = 0; i < source.size(); i++) if (source.get(i) instanceof Member member) member.btaopt$detach(this);
        escaped = true;
    }

    public static int coverage(double lo, double hi) {
        if (!(lo <= hi && lo >= -33554432 && hi <= 33554432)) return 65535;
        int a = (int) Math.floor(lo), b = (int) Math.floor(hi);
        if (b - a >= 15) return 65535;
        int bits = ((1 << (b - a + 1)) - 1) << (a & 15);
        return (bits | bits >>> 16) & 65535;
    }

    private static long mask(int x, int y, int z) {
        return x | (long) y << 16 | (long) z << 32;
    }

    public void moving(int index) {
        // Include a moving object even when a nested callback examines a transient box.
        if (TickSlicer.logicalThread() != owner) {
            escaped = true;
            return;
        }
        revision++;
        moving[index >>> 6] |= 1L << index;
    }

    public void locate(int index, AABBd box) {
        if (TickSlicer.logicalThread() != owner) {
            escaped = true;
            return;
        }
        int word = index >>> 6;
        long bit = 1L << index;
        long cells = mask(coverage(box.minX, box.maxX), coverage(box.minY, box.maxY), coverage(box.minZ, box.maxZ));
        long change = masks[index] ^ cells;
        if (change != 0 || (moving[word] & bit) != 0) revision++;
        while (change != 0) {
            axes[48 * word + Long.numberOfTrailingZeros(change)] ^= bit;
            change &= change - 1;
        }
        masks[index] = cells;
        moving[word] &= ~bit;
    }

    private long union(int base, int mask) {
        long bits = 0;
        while (mask != 0) {
            bits |= axes[base + Integer.numberOfTrailingZeros(mask)];
            mask &= mask - 1;
        }
        return bits;
    }

    public boolean query(List<Entity> entities, AABBd box, List<Entity> out, boolean itemsOnly, Entity exclude) {
        if (escaped || source != entities || source.size() != masks.length || TickSlicer.logicalThread() != owner)
            return false;
        int x = coverage(box.minX, box.maxX), y = coverage(box.minY, box.maxY), z = coverage(box.minZ, box.maxZ);
        int start = out.size();
        long mask = mask(x, y, z);
        // Cache a proof that no occupied cells overlap. A miss on exact
        // coordinates within occupied cells cannot be reused after motion.
        if (emptyRevision != revision || emptyItemsOnly != itemsOnly || (mask & ~emptyMask) != 0) {
            long candidates = 0;
            for (int word = 0; word < moving.length; word++) {
                int base = word * 48;
                long bits = union(base, x) & union(base + 16, y) & union(base + 32, z) | moving[word];
                if (!itemsOnly) bits |= others[word];
                candidates |= bits;
                while (bits != 0) {
                    Entity entity = source.get((word << 6) + Long.numberOfTrailingZeros(bits));
                    if (entity != exclude && entity.bb.intersectsAABB(box)) out.add(entity);
                    bits &= bits - 1;
                }
            }
            if (candidates == 0) {
                emptyMask = mask;
                emptyItemsOnly = itemsOnly;
                emptyRevision = revision;
            }
        }
        if (AUDIT) {
            for (Entity entity : source) {
                if (entity != exclude
                        && (!itemsOnly || entity instanceof EntityItem)
                        && entity.bb.intersectsAABB(box)
                        && (start == out.size() || out.get(start++) != entity))
                    throw new AssertionError("item query order");
            }
            if (start != out.size()) throw new AssertionError("extra item");
            if (itemsOnly && ++checks == 256) System.out.println("AUDIT exact item queries=256");
            if (!itemsOnly && ++mixed == 256) System.out.println("AUDIT exact mixed queries=256");
        }
        return true;
    }
}
