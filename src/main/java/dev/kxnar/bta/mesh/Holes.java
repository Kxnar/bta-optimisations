package dev.kxnar.bta.mesh;

/**
 * Which parts of the block atlas have none, so that a quad covers all pixels it
 * touches and its shader does not have to look. Taken when the world gets a new
 * set of meshes, as it does after every change of the textures. Moving pictures
 * may get holes later and count as having some.
 */
public final class Holes {
    /** Null as long as nothing is known. */
    static volatile Holes current;

    private final int w,h;
    /** A bit per texel. */
    private final long[] some;
    /** An upload has put a hole where there was none. */
    public volatile boolean stale;

    public Holes(int w,int h) {
        this.w=w;
        this.h=h;
        some=new long[w*h+63>>6];
    }

    public void add(int x,int y) { some[y*w+x>>6]|=1L<<y*w+x; }

    public void add(int x,int y,int width,int height) {
        for (int j=y;j<y+height;j++) for (int i=x;i<x+width;i++) add(i,j);
    }

    public boolean at(int x,int y) { return (some[y*w+x>>6]>>>y*w+x&1)!=0; }

    boolean none(float u0,float v0,float u1,float v1) {
        if (!(u0>=0 && v0>=0 && u1<=1 && v1<=1)) return false;
        // Borders between pictures are exact but for rounding.
        int x0=(int)(u0*w+.01f),x1=(int)Math.ceil(u1*w-.01f),y1=(int)Math.ceil(v1*h-.01f);
        for (int y=(int)(v0*h+.01f);y<y1;y++) for (int i=y*w+x0,end=y*w+x1;i<end;i=(i|63)+1) {
            long bits=some[i>>6]>>>i;
            if (end-i<64) bits&=(1L<<end-i)-1;
            if (bits!=0) return false;
        }
        return true;
    }

    /** For meshes made from now on. Game thread. */
    static void refresh() {
        var store=TerrainView.MAIN.store();
        current=store==null?null:store.holes();
    }
}
