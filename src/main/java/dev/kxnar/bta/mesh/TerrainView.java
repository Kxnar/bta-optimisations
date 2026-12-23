package dev.kxnar.bta.mesh;

import java.util.Arrays;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.TilePos;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/**
 * What each section of BTA's renderer grid shows, and which of them the camera
 * can see. A search starts in the camera's section and only passes from face to
 * face where {@link Openings} connects them, always away from the camera and only
 * inside the frustum. A straight line from the eye to any visible block follows
 * such a path, so a section that is not reached cannot contribute a pixel.
 *
 * Sections come out nearest first. One thread at a time.
 */
public final class TerrainView {
    public static final TerrainView MAIN=new TerrainView();
    private static final boolean SEARCH=!Boolean.getBoolean("btaopt.disable.occlusion");

    /** Two render passes per section, at {@code slot*2+pass}. */
    public static final int PASSES=2;
    /** Stored packets, or -1. */
    public int[] address=new int[0];
    public int[] words;
    public Packet[] parts;
    /** Block position of the section in each slot. */
    public int[] atX,atY,atZ;
    private long[] openings;
    private boolean[] loose;
    private int looseCount;

    /** Slots to draw, nearest first. */
    public int[] visible=new int[0];
    public int count;
    /** The camera, as last given to {@link #update}. */
    public double eyeX,eyeY,eyeZ;
    /** Whether faces that point away from the eye may be skipped. */
    public boolean oneEye;
    /** Whether no visible section comes before one that hides part of it. */
    public boolean ordered;
    /** Changes whenever {@link #visible} or something shown in it does. */
    public long version;

    private Packet.Store store;
    private int xs,ys,zs,nx,ny,nz,firstX,firstZ;
    /** Slot of the lowest section of each grid column, in world order. */
    private int[] columns=new int[0];
    /** Per node of the search: stamp&lt;&lt;7, rejected, and the faces it was entered through. */
    private int[] marks=new int[0],queue=new int[0];
    private int stamp;
    private final float[] planes=new float[24];
    private float[] px,py,pz;
    private final Matrix4f clip=new Matrix4f(),last=new Matrix4f(),inverse=new Matrix4f();
    private final Vector4f eye=new Vector4f();
    private double baseX,baseY,baseZ;
    private boolean stale=true,covered;
    private long searches,reuses,reached,tested;

    public void store(Packet.Store store) { this.store=store; }
    public Packet.Store store() { return store; }

    /** Meshes in memory, for the debug screen. */
    public int stored() {
        int n=0;
        for (int at:address) if (at>=0) n++;
        return n;
    }

    // ---- Contents.

    /** BTA made a new grid. */
    void resize(int xs,int ys,int zs) {
        settle();
        for (int slot=0;slot<address.length/2;slot++) clear(slot);
        this.xs=nx=xs;
        this.ys=ys;
        this.zs=nz=zs;
        // One open layer above and below the world.
        ny=ys+2;
        int slots=xs*ys*zs;
        address=new int[slots*2];
        Arrays.fill(address,-1);
        words=new int[slots*2];
        parts=new Packet[slots*2];
        atX=new int[slots];
        atY=new int[slots];
        atZ=new int[slots];
        openings=new long[slots];
        Arrays.fill(openings,Openings.ALL);
        loose=new boolean[slots];
        looseCount=0;
        visible=new int[slots];
        count=0;
        columns=new int[xs*zs];
        if (store!=null) store.expect(xs*zs);
        marks=new int[nx*ny*nz];
        queue=new int[nx*ny*nz];
        stamp=0;
        px=new float[6*nx];
        py=new float[6*ny];
        pz=new float[6*nz];
        stale=true;
    }

    /** The grid now covers the square of columns that starts here. */
    void place(int firstX,int firstZ) {
        settle();
        this.firstX=firstX;
        this.firstZ=firstZ;
        for (int z=0;z<zs;z++) for (int x=0;x<xs;x++)
            columns[z*xs+x]=Math.floorMod(firstZ+z,zs)*ys*xs+Math.floorMod(firstX+x,xs);
        stale=true;
    }

    /** Forget one slot, which then counts as see-through. */
    void clear(int slot) {
        settle();
        for (int i=slot*2;i<slot*2+2;i++) {
            if (address[i]>=0) store.free(address[i],words[i]);
            address[i]=-1;
            parts[i]=null;
        }
        if (loose[slot]) looseCount--;
        loose[slot]=false;
        openings[slot]=Openings.ALL;
        stale=true;
    }

    void show(int slot,int x,int y,int z,SectionMesh mesh) {
        clear(slot);
        atX[slot]=x;
        atY[slot]=y;
        atZ[slot]=z;
        openings[slot]=mesh.openings;
        for (int pass=0;pass<2;pass++) {
            Packet packet=pass==0?mesh.solid:mesh.translucent;
            if (packet==null) continue;
            int i=slot*2+pass;
            parts[i]=packet.trim();
            if (store!=null) {
                address[i]=store.put(packet);
                words[i]=packet.size+15>>4;
            }
            if (!loose[slot] && packet.loose()) {
                loose[slot]=true;
                looseCount++;
            }
        }
    }

    // ---- Another thread may search and read this for the current frame.

    private Runnable wait;
    /** Until {@code wait} has run, another thread owns all of this. */
    public void busy(Runnable wait) { this.wait=wait; }
    /** Take it back. */
    public void settle() {
        var w=wait;
        if (w==null) return;
        wait=null;
        w.run();
    }
    /** Lowest column of the grid, and its size. */
    public int firstX() { return firstX; }
    public int firstZ() { return firstZ; }
    public int width() { return nx; }

    // ---- Search.

    private final Matrix4f base=new Matrix4f();
    private static final TilePos cell=new TilePos();

    /** Find what the next terrain pass shows, using the matrices it will be drawn with. */
    public void look(World world,double x,double y,double z) {
        GLRenderer.viewM4f().mul(GLRenderer.modelM4f(),base);
        update(GLRenderer.projectionM4f(),base,x,y,z,buried(world,x,y,z));
    }

    // Walls only hide what is behind them from an eye outside of them.
    public static boolean buried(World world,double x,double y,double z) {
        final double r=0.1;
        int x1=(int)Math.floor(x+r),y1=(int)Math.floor(y+r),z1=(int)Math.floor(z+r);
        for (int i=(int)Math.floor(x-r);i<=x1;i++) for (int j=(int)Math.floor(y-r);j<=y1;j++)
            for (int k=(int)Math.floor(z-r);k<=z1;k++)
                if (j>=0 && j<256 && world.isBlockOpaqueCube(cell.set(i,j,k))) return true;
        return false;
    }

    /**
     * Find what to draw.
     * @param projection of clip space with depth from -1 to 1
     * @param view applied to positions relative to x, y, z
     * @param x,y,z where the matrices' origin is
     * @param sealed the eye is inside a solid block, so walls hide nothing
     */
    public void update(Matrix4f projection,Matrix4f view,double x,double y,double z,boolean sealed) {
        if (columns.length==0) return;
        projection.mul(view,clip);
        if (!stale && x==baseX && y==baseY && z==baseZ && clip.equals(last) && covered==!sealed) {
            reuses++;
            return;
        }
        searches++;
        stale=false;
        covered=!sealed;
        last.set(clip);
        baseX=x;
        baseY=y;
        baseZ=z;
        version++;
        // With perspective every line of sight passes through one point.
        oneEye=projection.m33()==0 && projection.m23()!=0 && view.isAffine() && clip.isFinite()
                && view.determinant3x3()>0;
        if (oneEye) {
            view.invertAffine(inverse).transform(eye.set(0,0,0,1));
            eyeX=x+eye.x;
            eyeY=y+eye.y;
            eyeZ=z+eye.z;
        }
        frustum(x,y,z);
        count=0;
        if (++stamp>=1<<24) {
            Arrays.fill(marks,0);
            stamp=1;
        }
        int cx=(int)Math.floor(eyeX/16)-firstX,cz=(int)Math.floor(eyeZ/16)-firstZ;
        int cy=Math.max(0,Math.min(ny-1,(int)Math.floor(eyeY/16)+1));
        // BTA draws no faces towards the outside of the world, so from above the Nether's
        // roof one looks through it into the caves.
        ordered=oneEye && cx>=0 && cx<nx && cz>=0 && cz<nz;
        // Each step of the search leads away from the eye, and so does a line of sight.
        if (ordered) search(cx,cy,cz,SEARCH && !sealed && cy>0 && cy<ny-1);
        else everything();
        if (looseCount!=0) strays();
    }

    private void frustum(double x,double y,double z) {
        float[] p=planes;
        Matrix4f m=clip;
        for (int i=0;i<6;i++) {
            float s=(i&1)==0?1:-1;
            int row=i>>1;
            p[4*i]=m.m03()+s*(row==0?m.m00():row==1?m.m01():m.m02());
            p[4*i+1]=m.m13()+s*(row==0?m.m10():row==1?m.m11():m.m12());
            p[4*i+2]=m.m23()+s*(row==0?m.m20():row==1?m.m21():m.m22());
            p[4*i+3]=m.m33()+s*(row==0?m.m30():row==1?m.m31():m.m32());
            float a=p[4*i],b=p[4*i+1],c=p[4*i+2];
            // The corner of a section that lies furthest along the normal, with some slack.
            float reach=16*(Math.max(a,0)+Math.max(b,0)+Math.max(c,0))+0.05f*(Math.abs(a)+Math.abs(b)+Math.abs(c))+p[4*i+3];
            for (int k=0;k<nx;k++) px[6*k+i]=a*(float)((firstX+k)*16-x)+reach;
            for (int k=0;k<ny;k++) py[6*k+i]=b*(float)((k-1)*16-y);
            for (int k=0;k<nz;k++) pz[6*k+i]=c*(float)((firstZ+k)*16-z);
            // The open layers have no outer bound.
            if (b<0) py[i]=Float.POSITIVE_INFINITY;
            if (b>0) py[6*(ny-1)+i]=Float.POSITIVE_INFINITY;
        }
    }

    private boolean inside(int x,int y,int z) {
        x*=6;
        y*=6;
        z*=6;
        float[] a=px,b=py,c=pz;
        for (int i=0;i<6;i++) if (a[x+i]+b[y+i]+c[z+i]<0) return false;
        return true;
    }

    private void search(int cx,int cy,int cz,boolean walls) {
        int[] marks=this.marks,queue=this.queue;
        int stamp=this.stamp<<7,layer=nx*ny,head=0,tail=0;
        marks[cz*layer+cy*nx+cx]=stamp|63;
        queue[tail++]=cx|cy<<10|cz<<20;
        while (head<tail) {
            int at=queue[head++],x=at&1023,y=at>>10&1023,z=at>>20;
            int node=z*layer+y*nx+x,out=63;
            if (y!=0 && y!=ny-1) {
                int slot=columns[z*xs+x]+(y-1)*xs;
                if (parts[slot*2]!=null || parts[slot*2+1]!=null) visible[count++]=slot;
                if (walls && head!=1) {
                    long open=openings[slot];
                    if (open!=Openings.ALL) {
                        out=0;
                        for (int in=marks[node]&63;in!=0;in&=in-1) out|=(int)(open>>>6*Integer.numberOfTrailingZeros(in));
                    }
                }
            }
            // A straight line never turns back towards the eye.
            if ((out&1)!=0 && x<=cx && x>0) tail=enter(node-1,x-1,y,z,2,stamp,tail);
            if ((out&2)!=0 && x>=cx && x<nx-1) tail=enter(node+1,x+1,y,z,1,stamp,tail);
            if ((out&4)!=0 && y<=cy && y>0) tail=enter(node-nx,x,y-1,z,8,stamp,tail);
            if ((out&8)!=0 && y>=cy && y<ny-1) tail=enter(node+nx,x,y+1,z,4,stamp,tail);
            if ((out&16)!=0 && z<=cz && z>0) tail=enter(node-layer,x,y,z-1,32,stamp,tail);
            if ((out&32)!=0 && z>=cz && z<nz-1) tail=enter(node+layer,x,y,z+1,16,stamp,tail);
        }
        reached+=count;
    }

    // Everything one step closer to the eye has already been taken from the queue
    // when a node's turn comes, so its set of entrances is complete by then.
    private int enter(int node,int x,int y,int z,int face,int stamp,int tail) {
        int mark=marks[node];
        if ((mark&~127)==stamp) {
            if ((mark&64)==0) marks[node]=mark|face;
            return tail;
        }
        tested++;
        if (!inside(x,y,z)) {
            marks[node]=stamp|64;
            return tail;
        }
        marks[node]=stamp|face;
        queue[tail]=x|y<<10|z<<20;
        return tail+1;
    }

    private void everything() {
        int stamp=this.stamp<<7;
        for (int z=0;z<nz;z++) for (int x=0;x<nx;x++) for (int y=1;y<ny-1;y++) {
            if (!inside(x,y,z)) continue;
            marks[(z*ny+y)*nx+x]=stamp|63;
            int slot=columns[z*xs+x]+(y-1)*xs;
            if (parts[slot*2]!=null || parts[slot*2+1]!=null) visible[count++]=slot;
        }
    }

    /** Sections with geometry outside their own cube, which the search does not account for. */
    private void strays() {
        int stamp=this.stamp<<7;
        for (int z=0;z<nz;z++) for (int x=0;x<nx;x++) {
            int slot=columns[z*xs+x];
            for (int y=1;y<ny-1;y++,slot+=xs) {
                if (!loose[slot]) continue;
                int mark=marks[(z*ny+y)*nx+x];
                if ((mark&~63)==stamp) continue;
                // BTA allows for six blocks on every side.
                if (hits(atX[slot]-6,atY[slot]-6,atZ[slot]-6,atX[slot]+22,atY[slot]+22,atZ[slot]+22)) visible[count++]=slot;
            }
        }
    }

    private boolean hits(double x0,double y0,double z0,double x1,double y1,double z1) {
        float[] p=planes;
        for (int i=0;i<24;i+=4) {
            float a=p[i],b=p[i+1],c=p[i+2];
            if (a*(float)((a>0?x1:x0)-baseX)+b*(float)((b>0?y1:y0)-baseY)+c*(float)((c>0?z1:z0)-baseZ)+p[i+3]<0) return false;
        }
        return true;
    }

    /** Whether any section that this box touches was reached. True outside the grid. */
    public boolean sees(double x0,double y0,double z0,double x1,double y1,double z1) {
        if (columns.length==0 || !SEARCH) return true;
        int ax=((int)Math.floor(x0)>>4)-firstX,bx=((int)Math.floor(x1)>>4)-firstX;
        int az=((int)Math.floor(z0)>>4)-firstZ,bz=((int)Math.floor(z1)>>4)-firstZ;
        if (ax<0 || az<0 || bx>=nx || bz>=nz) return true;
        int ay=Math.max(0,Math.min(ny-1,((int)Math.floor(y0)>>4)+1)),by=Math.max(0,Math.min(ny-1,((int)Math.floor(y1)>>4)+1));
        if ((bx-ax)*(by-ay)*(bz-az)>64) return true;
        int stamp=this.stamp<<7;
        for (int z=az;z<=bz;z++) for (int y=ay;y<=by;y++) for (int x=ax;x<=bx;x++)
            if ((marks[(z*ny+y)*nx+x]&~63)==stamp) return true;
        return false;
    }

    public String stats() {
        return " searches="+searches+" view_reuses="+reuses+" reached="+(searches==0?0:reached/searches)
                +" tested="+(searches==0?0:tested/searches)+" sections="+Arrays.stream(address).filter(a->a>=0).count()
                +" loose="+looseCount;
    }
}
