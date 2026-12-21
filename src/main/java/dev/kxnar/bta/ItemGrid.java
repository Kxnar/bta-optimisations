package dev.kxnar.bta;

import java.util.*;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.entity.EntityItem;
import net.minecraft.core.entity.vehicle.EntityBoat;
import org.joml.primitives.AABBd;

/**
 * Two-block cells on each axis, addressed modulo 16 blocks. Aliases add candidates
 * but never remove them. Set bit positions are the original section list indexes.
 */
public final class ItemGrid {
    public interface Member {
        boolean btaopt$attach(ItemGrid grid,int index);
        void btaopt$detach(ItemGrid grid);
        void btaopt$moving();
        void btaopt$moved();
    }

    private static final boolean AUDIT=Boolean.getBoolean("btaopt.audit");
    private final int[] masks;
    private final long[] axes, moving, others;
    private final List<Entity> source;
    private final Thread owner=Thread.currentThread();
    private volatile boolean escaped;
    private int checks, mixed;
    private int emptyMask;
    private long revision,emptyRevision=-1;
    private boolean emptyItemsOnly;

    private ItemGrid(List<Entity> entities) {
        source=entities;
        masks=new int[entities.size()];
        moving=new long[(masks.length+63)/64];
        axes=new long[moving.length*24];
        others=new long[moving.length];
    }

    public static ItemGrid build(List<Entity> entities) {
        return build(entities,false);
    }

    public static ItemGrid build(List<Entity> entities,boolean boats) {
        if (entities.getClass()!=ArrayList.class || entities.size()<(boats?8:48) || entities.size()>2048) return null;
        var grid=new ItemGrid(entities);
        for (int i=0;i<entities.size();++i) {
            Entity e=entities.get(i);
            if (!boats && e!=null && !(e instanceof EntityItem)) {
                grid.others[i>>>6]|=1L<<i;
                continue;
            }
            if (e==null || e.getClass()!=(boats?EntityBoat.class:EntityItem.class) || !(e instanceof Member member)
                    || !member.btaopt$attach(grid,i)) {
                grid.drop();
                return null;
            }
        }
        return grid;
    }

    public void drop() {
        for (int i=0;i<source.size();i++)
            if (source.get(i) instanceof Member member) member.btaopt$detach(this);
        escaped=true;
    }

    static int coverage(double lo,double hi) {
        if (!(lo<=hi && lo>=-33554432 && hi<=33554432)) return 255;
        int a=((int)Math.floor(lo))>>1;
        int b=((int)Math.floor(hi))>>1;
        if (b-a>=7) return 255;
        int bits=((1<<(b-a+1))-1)<<(a&7);
        return (bits | bits>>>8)&255;
    }

    public void moving(int index) {
        // Include a moving object even when a nested callback examines a transient box.
        if (Thread.currentThread()!=owner) { escaped=true; return; }
        revision++;
        moving[index>>>6] |= 1L<<index;
    }

    public void locate(int index,AABBd box) {
        if (Thread.currentThread()!=owner) { escaped=true; return; }
        int word=index>>>6;
        long bit=1L<<index;
        int cells=coverage(box.minX,box.maxX) | coverage(box.minY,box.maxY)<<8 | coverage(box.minZ,box.maxZ)<<16;
        int change=masks[index]^cells;
        if (change!=0 || (moving[word]&bit)!=0) revision++;
        while (change!=0) {
            axes[24*word+Integer.numberOfTrailingZeros(change)]^=bit;
            change&=change-1;
        }
        masks[index]=cells;
        moving[word]&=~bit;
    }

    private long union(int base,int mask) {
        long bits=0;
        while (mask!=0) {
            bits|=axes[base+Integer.numberOfTrailingZeros(mask)];
            mask&=mask-1;
        }
        return bits;
    }

    public boolean query(List<Entity> entities,AABBd box,List<Entity> out,boolean itemsOnly,Entity exclude) {
        if (escaped || source!=entities || source.size()!=masks.length || Thread.currentThread()!=owner) return false;
        int x=coverage(box.minX,box.maxX), y=coverage(box.minY,box.maxY), z=coverage(box.minZ,box.maxZ);
        int start=out.size();
        int mask=x | y<<8 | z<<16;
        // Cache a proof that no occupied cells overlap. A miss on exact
        // coordinates within occupied cells cannot be reused after motion.
        boolean empty=true;
        if (emptyRevision!=revision || emptyItemsOnly!=itemsOnly || (mask&~emptyMask)!=0)
        for (int word=0;word<moving.length;word++) {
            int base=word*24;
            long bits=union(base,x) & union(base+8,y) & union(base+16,z) | moving[word];
            if (!itemsOnly) bits|=others[word];
            if (bits!=0) empty=false;
            while (bits!=0) {
                Entity e=source.get((word<<6)+Long.numberOfTrailingZeros(bits));
                if (e!=exclude && e.bb.intersectsAABB(box)) out.add(e);
                bits&=bits-1;
            }
        }
        if (empty) {
            emptyMask=mask;
            emptyItemsOnly=itemsOnly;
            emptyRevision=revision;
        }
        if (AUDIT) {
            for (Entity e : source) {
                if (e!=exclude && (!itemsOnly || e instanceof EntityItem) && e.bb.intersectsAABB(box)
                        && (start==out.size() || out.get(start++)!=e))
                    throw new AssertionError("item query order");
            }
            if (start!=out.size()) throw new AssertionError("extra item");
            if (itemsOnly && ++checks==256) System.out.println("AUDIT exact item queries=256");
            if (!itemsOnly && ++mixed==256) System.out.println("AUDIT exact mixed queries=256");
        }
        return true;
    }
}
