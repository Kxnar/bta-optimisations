package dev.kxnar.bta;

import java.util.*;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.World;
import net.minecraft.core.world.lighting.LightingEngineLegacy;

/** BTA only expands the twelve most recent updates. Keep that mutable
 * window intact. Older boxes are stored as two position words in LIFO
 * order, restoring a mutable box when they reenter the window. */
public abstract class LightStack extends LightingEngineLegacy {
    private LightStack(World world) { super(world); }

    static long pack(int x,int y,int z) {
        return (x&0x3ffffffL) | ((z&0x3ffffffL)<<26) | ((y&2047L)<<52);
    }
    static int x(long p) { return (int)(p<<38>>38); }
    static int y(long p) { return (int)(p<<1>>53); }
    static int z(long p) { return (int)(p<<12>>38); }

    public static final class Queue extends AbstractList<LightUpdate> {
        private int size;
        private long[] positions=new long[128];
        private LightUpdate[] live=new LightUpdate[64];

        @Override public int size() { return size; }

        @Override public boolean add(LightUpdate value) {
            if (size==live.length) {
                live=Arrays.copyOf(live,size*2);
                positions=Arrays.copyOf(positions,size*4);
            }
            if (size>=12) seal(size-12);
            live[size++]=value;
            modCount++;
            return true;
        }

        private void seal(int i) {
            LightUpdate b=live[i];
            if (b==null || b.getClass()!=LightUpdate.class || b.layer==null) return;
            long lo=pack(b.minX,b.minY,b.minZ),hi=pack(b.maxX,b.maxY,b.maxZ);
            // Exceptional coordinates must retain the full integer representation.
            if (x(lo)!=b.minX || y(lo)!=b.minY || z(lo)!=b.minZ
                    || x(hi)!=b.maxX || y(hi)!=b.maxY || z(hi)!=b.maxZ) return;
            positions[2*i]=lo | (b.layer==LightLayer.Sky?Long.MIN_VALUE:0);
            positions[2*i+1]=hi;
            live[i]=null;
        }

        @Override public LightUpdate get(int i) {
            Objects.checkIndex(i,size);
            if (live[i]!=null) return live[i];
            long a=positions[2*i],b=positions[2*i+1];
            return live[i]=new LightUpdate(a<0?LightLayer.Sky:LightLayer.Block,
                    x(a),y(a),z(a),x(b),y(b),z(b));
        }

        @Override public LightUpdate remove(int i) {
            LightUpdate update=get(i);
            removeRange(i,i+1);
            return update;
        }

        @Override protected void removeRange(int from,int to) {
            Objects.checkFromToIndex(from,to,size);
            if (size!=to) {
                System.arraycopy(positions,2*to,positions,2*from,2*(size-to));
                System.arraycopy(live,to,live,from,size-to);
            }
            int end=size-(to-from);
            Arrays.fill(live,end,size,null);
            size=end;
            modCount++;
        }
    }
}
