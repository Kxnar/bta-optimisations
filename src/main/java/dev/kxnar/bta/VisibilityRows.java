package dev.kxnar.bta;

import java.util.BitSet;
import net.minecraft.client.render.culling.CameraFrustum;
import net.minecraft.client.render.terrain.ChunkRenderer;
import net.minecraft.core.world.pos.TilePosc;

/** Ordered 16-slot runs over BTA's circular renderer array. A run may wrap
 * across either axis, so bounds come from actual slots after every reset.
 * Keep the stock delayed recheck of previously visible sections. */
public final class VisibilityRows {
    private static final boolean AUDIT=Boolean.getBoolean("btaopt.audit");
    private final int[] active,visible,dirty;
    private final int[] x,y,z,limits;
    public VisibilityRows(int count) {
        int n=(count+15)>>>4;
        active=new int[n]; visible=new int[n]; dirty=new int[n];
        x=new int[count]; y=new int[count]; z=new int[count];
        limits=new int[n*6];
    }
    public void change(int i,boolean live,boolean seen) {
        int r=i>>>4,bit=1<<(i&15);
        active[r]=live?active[r]|bit:active[r]&~bit;
        visible[r]=seen?visible[r]|bit:visible[r]&~bit;
        dirty[r]=1;
    }
    public void seen(int i,boolean value) {
        int r=i>>>4,bit=1<<(i&15);
        visible[r]=value?visible[r]|bit:visible[r]&~bit;
    }
    private void refresh(int r,ChunkRenderer[] list) {
        int lowX=Integer.MAX_VALUE,lowY=lowX,lowZ=lowX;
        int highX=Integer.MIN_VALUE,highY=highX,highZ=highX;
        for (int m=active[r];m!=0;m&=m-1) {
            int i=(r<<4)+Integer.numberOfTrailingZeros(m);
            TilePosc p=((TrackedSlot)list[i]).btaopt$position();
            x[i]=p.x(); y[i]=p.y(); z[i]=p.z();
            lowX=Math.min(lowX,x[i]); lowY=Math.min(lowY,y[i]); lowZ=Math.min(lowZ,z[i]);
            highX=Math.max(highX,x[i]); highY=Math.max(highY,y[i]); highZ=Math.max(highZ,z[i]);
        }
        int a=r*6;
        limits[a]=lowX; limits[a+1]=lowY; limits[a+2]=lowZ;
        limits[a+3]=highX; limits[a+4]=highY; limits[a+5]=highZ;
        dirty[r]=0;
    }
    public void cull(ChunkRenderer[] list,BitSet pending,int step,CameraFrustum f,float t,ViewState view) {
        int lane=1<<(-step&15);
        for (int r=0;r<active.length;r++) {
            int live=active[r];
            if (live==0) continue;
            int defer=live&visible[r]&~lane;
            for (int bits=defer;bits!=0;bits&=bits-1) pending.set((r<<4)+Integer.numberOfTrailingZeros(bits));
            int check=live&~defer;
            if (check==0) continue;
            if (dirty[r]!=0) refresh(r,list);
            int a=r*6;
            boolean reject=Integer.bitCount(check)>2 && view.outside(limits[a],limits[a+1],limits[a+2],
                    limits[a+3],limits[a+4],limits[a+5]);
            if (reject && !AUDIT) check&=visible[r];
            for (int bits=check;bits!=0;bits&=bits-1) {
                int b=Integer.numberOfTrailingZeros(bits),i=(r<<4)+b;
                boolean result=!reject && !view.outside(x[i],y[i],z[i]);
                if (!AUDIT && result==((visible[r]&(1<<b))!=0)) continue;
                list[i].cull(f,t);
                if (AUDIT && result!=list[i].visible) throw new AssertionError("stale grouped visibility "+i);
            }
        }
    }
}
