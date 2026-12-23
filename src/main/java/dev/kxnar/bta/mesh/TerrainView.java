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
    /** Packed extents of water, or 0. */
    public long[] waterBox=new long[0];
    /**
     * Everything it takes to draw the first pass of a slot, in one cache line. This thread sleeps between
     * frames, so what it reads usually comes from main memory, and lists are as slow as the lines they take.
     * The position, the address with its flags, the extent with {@link #KIND}, the number of quads, and
     * the lengths of the runs in {@link Packet#starts}, two to a word.
     */
    public int[] rows=new int[0];
    /** Rows start at a multiple of 64 bytes, behind the header and some room. */
    public static final int ROW=16,FIRST=12,AT=3,BOX=4,QUADS=6,RUNS=7;
    /** Where the upper word of the extent says how to read the runs. */
    public static final int KIND=16;
    /** All quads in one run; runs, but none with holes; runs of both kinds; only {@link Packet#starts} has them. */
    public static final int WHOLE=0,FULL=1,BOTH=2,LONG=3;
    /**
     * What the search needs of each section, with the sections of a column next to each other: its
     * {@link Openings}, and above them bit 0: has any geometry; bit 1: openings!=ALL; bit 2: has solid; bit 3: has water.
     */
    private long[] cells=new long[0];
    private static final int MASK=56;
    /** Slot and position of those with geometry outside their cube, and where a slot is in there. */
    private int[] loose=new int[0],loosePos=new int[0];
    private int looseCount;

    /** Slots to draw, nearest first. */
    public int[] visible=new int[0],visibleSolid=new int[0],visibleWater=new int[0];
    public int count,solidCount,waterCount;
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
    /** The same in {@link #cells}. */
    private int[] stacks=new int[0];
    /** Per node of the search, with those of a column next to each other: the faces it was entered through, or OUTSIDE. */
    private byte[] marks=new byte[0];
    private static final int OUTSIDE=64;
    private int[] queue=new int[0];
    /** Lowest and highest layer of each grid column inside the frustum. */
    private float[] lowest=new float[0],highest=new float[0];
    private final float[] planes=new float[24];
    private float[] alongX=new float[0];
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
        waterBox=new long[slots];
        rows=new int[FIRST+slots*ROW];
        cells=new long[slots];
        Arrays.fill(cells,Openings.ALL);
        loose=new int[slots*4];
        loosePos=new int[slots];
        Arrays.fill(loosePos,-1);
        looseCount=0;
        visible=new int[slots];
        visibleSolid=new int[slots];
        visibleWater=new int[slots];
        count=solidCount=waterCount=0;
        columns=new int[xs*zs];
        stacks=new int[xs*zs];
        if (store!=null) store.expect(xs*zs);
        marks=new byte[nx*ny*nz];
        queue=new int[nx*ny*nz];
        lowest=new float[nx*nz];
        highest=new float[nx*nz];
        alongX=new float[nx];
        stale=true;
    }

    private static long packBox(byte[] b) {
        if (b==null) return 0L;
        return (b[0]&0xffL)|(b[1]&0xffL)<<8|(b[2]&0xffL)<<16|(b[3]&0xffL)<<24|(b[4]&0xffL)<<32|(b[5]&0xffL)<<40|Long.MIN_VALUE;
    }

    /** The grid now covers the square of columns that starts here. */
    void place(int firstX,int firstZ) {
        settle();
        this.firstX=firstX;
        this.firstZ=firstZ;
        for (int z=0;z<zs;z++) for (int x=0;x<xs;x++) {
            int sx=Math.floorMod(firstX+x,xs),sz=Math.floorMod(firstZ+z,zs);
            columns[z*xs+x]=sz*ys*xs+sx;
            stacks[z*xs+x]=(sz*xs+sx)*ys;
        }
        stale=true;
    }

    private int cell(int slot) {
        int row=slot/xs;
        return (row/ys*xs+slot%xs)*ys+row%ys;
    }

    /** Forget one slot, which then counts as see-through. */
    void clear(int slot) {
        settle();
        clearFast(slot);
    }

    /** Forget all sections in a column after {@link #settle()}. */
    void clearColumn(int baseSlot,int ys,int xs) {
        for (int y=0,slot=baseSlot;y<ys;y++,slot+=xs) clearFast(slot);
    }

    private void clearFast(int slot) {
        int i=slot*2,cell=cell(slot);
        if (address[i]<0 && address[i+1]<0 && cells[cell]>>>MASK==0 && loosePos[slot]<0) return;
        if (address[i]>=0) { store.free(address[i],words[i]); address[i]=-1; }
        parts[i]=null;
        if (address[i+1]>=0) { store.free(address[i+1],words[i+1]); address[i+1]=-1; }
        parts[i+1]=null;
        int lp=loosePos[slot];
        if (lp>=0) {
            int from=--looseCount*4;
            loosePos[loose[from]]=lp;
            System.arraycopy(loose,from,loose,lp*4,4);
            loosePos[slot]=-1;
        }
        cells[cell]=Openings.ALL;
        waterBox[slot]=0;
        stale=true;
    }

    void show(int slot,int x,int y,int z,SectionMesh mesh) {
        clear(slot);
        atX[slot]=x;
        atY[slot]=y;
        atZ[slot]=z;
        int mask=mesh.openings!=Openings.ALL?2:0;
        for (int pass=0;pass<2;pass++) {
            Packet packet=pass==0?mesh.solid:mesh.translucent;
            if (packet==null) continue;
            int i=slot*2+pass;
            Packet trimmed=packet.trim();
            parts[i]=trimmed;
            if (store!=null) {
                address[i]=store.put(packet);
                words[i]=packet.size+15>>4;
            }
            packet.release();
            if (pass==0) {
                mask|=5;
                row(slot,address[i],trimmed);
            } else {
                mask|=9;
                waterBox[slot]=packBox(trimmed.box);
            }
            if (loosePos[slot]<0 && packet.loose()) {
                loosePos[slot]=looseCount;
                int at=looseCount++*4;
                loose[at]=slot;
                loose[at+1]=x;
                loose[at+2]=y;
                loose[at+3]=z;
            }
        }
        cells[cell(slot)]=mesh.openings|(long)mask<<MASK;
        stale=true;
    }

    private void row(int slot,int address,Packet packet) {
        int[] rows=this.rows,starts=packet.starts;
        int o=FIRST+slot*ROW,kind=WHOLE;
        if (starts!=null) {
            kind=starts[Facing.COUNT]==starts[2*Facing.COUNT]?FULL:BOTH;
            if (starts[0]!=0) kind=LONG;
            for (int run=0;run<2*Facing.COUNT;run+=2) {
                int a=starts[run+1]-starts[run],b=starts[run+2]-starts[run+1];
                if ((a|b)>>>16!=0) kind=LONG;
                rows[o+RUNS+(run>>1)]=a|b<<16;
            }
        }
        long box=packBox(packet.box)|(long)kind<<32+KIND;
        rows[o]=atX[slot];
        rows[o+1]=atY[slot];
        rows[o+2]=atZ[slot];
        rows[o+AT]=address|packet.flags;
        rows[o+BOX]=(int)box;
        rows[o+BOX+1]=(int)(box>>>32);
        rows[o+QUADS]=packet.quads;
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
                if (j>=0 && j<256 && world.isBlockLoaded(cell.set(i,j,k)) && world.isBlockOpaqueCube(cell)) return true;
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
        count=solidCount=waterCount=0;
        Arrays.fill(marks,(byte)0);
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
        float[] ax=alongX,lowest=this.lowest,highest=this.highest;
        int nx=this.nx,top=ny-1;
        // The eye's height in layers of nodes, which have an open one below the world.
        float level=(float)(y/16+1);
        Arrays.fill(lowest,0);
        Arrays.fill(highest,top);
        int upright=0;
        for (int i=0;i<6;i++) {
            float s=(i&1)==0?1:-1;
            int row=i>>1;
            p[4*i]=m.m03()+s*(row==0?m.m00():row==1?m.m01():m.m02());
            p[4*i+1]=m.m13()+s*(row==0?m.m10():row==1?m.m11():m.m12());
            p[4*i+2]=m.m23()+s*(row==0?m.m20():row==1?m.m21():m.m22());
            p[4*i+3]=m.m33()+s*(row==0?m.m30():row==1?m.m31():m.m32());
            float b=p[4*i+1],scale=-1/(16*b);
            if (Math.abs(b)<=1e-4f*(Math.abs(p[4*i])+Math.abs(p[4*i+2]))) {
                upright|=1<<i;
                continue;
            }
            float reach=along(i,x);
            for (int k=0;k<nz;k++) {
                float az=p[4*i+2]*(float)((firstZ+k)*16-z)+reach;
                int at=k*nx;
                if (b>0) for (int n=0;n<nx;n++) lowest[at+n]=Math.max(lowest[at+n],(ax[n]+az)*scale+level-0.001f);
                else for (int n=0;n<nx;n++) highest[at+n]=Math.min(highest[at+n],(ax[n]+az)*scale+level+0.001f);
            }
        }
        // The open layers have no outer bound.
        for (int n=0;n<nx*nz;n++) {
            lowest[n]=Math.min(lowest[n],top);
            highest[n]=Math.max(highest[n],0);
        }
        // Planes that hardly depend on the height take whole columns.
        for (int i=0;i<6;i++) if ((upright>>i&1)!=0) {
            float reach=along(i,x)+Math.abs(p[4*i+1])*(float)(Math.abs(y)+16*ny);
            for (int k=0;k<nz;k++) {
                float az=p[4*i+2]*(float)((firstZ+k)*16-z)+reach;
                for (int n=0;n<nx;n++) if (ax[n]+az<0) highest[k*nx+n]=-1;
            }
        }
    }

    /** Fills {@link #alongX} for a plane, and gives how far a section reaches beyond its lowest corner, with some slack. */
    private float along(int plane,double x) {
        float a=planes[4*plane],b=planes[4*plane+1],c=planes[4*plane+2];
        for (int k=0;k<nx;k++) alongX[k]=a*(float)((firstX+k)*16-x);
        return 16*(Math.max(a,0)+Math.max(b,0)+Math.max(c,0))+0.05f*(Math.abs(a)+Math.abs(b)+Math.abs(c))+planes[4*plane+3];
    }

    private boolean inside(int x,int y,int z) {
        int c=z*nx+x;
        return y>=lowest[c] && y<=highest[c];
    }

    private void search(int cx,int cy,int cz,boolean walls) {
        byte[] marks=this.marks;
        int[] queue=this.queue,cols=this.columns,stacks=this.stacks,vis=this.visible,vSol=this.visibleSolid,vWat=this.visibleWater;
        long[] cells=this.cells;
        int nx=this.nx,ny=this.ny,nz=this.nz,xs=this.xs,layer=nx*ny,head=0,tail=0;
        int cnt=0,sCnt=0,wCnt=0;
        marks[(cz*nx+cx)*ny+cy]=63;
        queue[tail++]=cx|cy<<10|cz<<20;
        while (head<tail) {
            int at=queue[head++],x=at&1023,y=at>>10&1023,z=at>>20;
            int column=z*nx+x,node=column*ny+y,out=63;
            if (y!=0 && y!=ny-1) {
                long cell=cells[stacks[column]+y-1];
                int m=(int)(cell>>>MASK);
                if (m!=0) {
                    if ((m&1)!=0) {
                        int slot=cols[column]+(y-1)*xs;
                        vis[cnt++]=slot;
                        if ((m&4)!=0) vSol[sCnt++]=slot;
                        if ((m&8)!=0) vWat[wCnt++]=slot;
                    }
                    if (walls && head!=1 && (m&2)!=0) {
                        out=0;
                        for (int in=marks[node]&63;in!=0;in&=in-1) out|=(int)(cell>>>6*Integer.numberOfTrailingZeros(in));
                    }
                }
            }
            // A straight line never turns back towards the eye.
            if ((out&1)!=0 && x<=cx && x>0) tail=enter(node-ny,column-1,at-1,y,2,tail);
            if ((out&2)!=0 && x>=cx && x<nx-1) tail=enter(node+ny,column+1,at+1,y,1,tail);
            if ((out&4)!=0 && y<=cy && y>0) tail=enter(node-1,column,at-(1<<10),y-1,8,tail);
            if ((out&8)!=0 && y>=cy && y<ny-1) tail=enter(node+1,column,at+(1<<10),y+1,4,tail);
            if ((out&16)!=0 && z<=cz && z>0) tail=enter(node-layer,column-nx,at-(1<<20),y,32,tail);
            if ((out&32)!=0 && z>=cz && z<nz-1) tail=enter(node+layer,column+nx,at+(1<<20),y,16,tail);
        }
        count=cnt;
        solidCount=sCnt;
        waterCount=wCnt;
        reached+=cnt;
    }

    // Everything one step closer to the eye has already been taken from the queue
    // when a node's turn comes, so its set of entrances is complete by then.
    private int enter(int node,int column,int at,int y,int face,int tail) {
        int mark=marks[node];
        if (mark!=0) {
            if (mark!=OUTSIDE) marks[node]=(byte)(mark|face);
            return tail;
        }
        tested++;
        if (y<lowest[column] || y>highest[column]) {
            marks[node]=OUTSIDE;
            return tail;
        }
        marks[node]=(byte)face;
        queue[tail]=at;
        return tail+1;
    }

    private void everything() {
        for (int z=0;z<nz;z++) for (int x=0;x<nx;x++) for (int y=1;y<ny-1;y++) {
            if (!inside(x,y,z)) continue;
            int column=z*nx+x;
            marks[column*ny+y]=63;
            int slot=columns[column]+(y-1)*xs;
            int m=(int)(cells[stacks[column]+y-1]>>>MASK);
            if ((m&1)!=0) {
                visible[count++]=slot;
                if ((m&4)!=0) visibleSolid[solidCount++]=slot;
                if ((m&8)!=0) visibleWater[waterCount++]=slot;
            }
        }
    }

    /** Sections with geometry outside their own cube, which the search does not account for. */
    private void strays() {
        for (int i=0;i<looseCount*4;i+=4) {
            int slot=loose[i],sx=loose[i+1],sy=loose[i+2],sz=loose[i+3];
            int gx=(sx>>4)-firstX,gy=(sy>>4)+1,gz=(sz>>4)-firstZ;
            if (gx>=0 && gx<nx && gy>=1 && gy<ny-1 && gz>=0 && gz<nz) {
                int mark=marks[(gz*nx+gx)*ny+gy];
                if (mark!=0 && mark!=OUTSIDE) continue;
            }
            // BTA allows for six blocks on every side.
            if (hits(sx-6,sy-6,sz-6,sx+22,sy+22,sz+22)) {
                visible[count++]=slot;
                int m=(int)(cells[cell(slot)]>>>MASK);
                if ((m&4)!=0) visibleSolid[solidCount++]=slot;
                if ((m&8)!=0) visibleWater[waterCount++]=slot;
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
        for (int z=az;z<=bz;z++) for (int x=ax;x<=bx;x++) for (int y=ay;y<=by;y++) {
            int mark=marks[(z*nx+x)*ny+y];
            if (mark!=0 && mark!=OUTSIDE) return true;
        }
        return false;
    }

    public String stats() {
        return " searches="+searches+" view_reuses="+reuses+" reached="+(searches==0?0:reached/searches)
                +" tested="+(searches==0?0:tested/searches)+" sections="+Arrays.stream(address).filter(a->a>=0).count()
                +" loose="+looseCount;
    }
}
