package dev.kxnar.bta.vk;

import java.nio.ByteBuffer;

/** What the alpha of a texture's first level looks like, kept up to date with every upload. */
final class Cover {
    private final int w,h;
    // A bit per texel that is neither empty nor solid.
    private long[] partial;
    // And per texel that is not solid.
    private long[] holes;
    /** Who relies on what this looked like at some time. */
    private dev.kxnar.bta.mesh.Holes known;
    /** Whether every alpha is 0 or 1, and whether all of them are 1. */
    boolean binary=true,solid=true;

    Cover(int w,int h) {
        this.w=w;
        this.h=h;
    }

    /** Four bytes per texel, alpha last. */
    void put(int x,int y,int width,int height,ByteBuffer data) {
        for (int row=0,j=data.position()+3;row<height;row++) {
            int at=(y+row)*w+x;
            for (int i=at;i<at+width;i++,j+=4) {
                byte a=data.get(j);
                if (a!=-1) {
                    if (holes==null) holes=new long[w*h+63>>6];
                    holes[i>>6]|=1L<<i;
                    if (known!=null && !known.at(i%w,y+row)) known.stale=true;
                } else if (holes!=null) holes[i>>6]&=~(1L<<i);
                if (a==0 || a==-1) {
                    solid&=a!=0;
                    if (partial!=null) partial[i>>6]&=~(1L<<i);
                    continue;
                }
                binary=solid=false;
                if (partial==null) partial=new long[w*h+63>>6];
                partial[i>>6]|=1L<<i;
            }
        }
    }

    /** Where the holes are now. */
    dev.kxnar.bta.mesh.Holes holes() {
        var result=new dev.kxnar.bta.mesh.Holes(w,h);
        if (holes!=null) for (int k=0;k<holes.length;k++) for (long some=holes[k];some!=0;some&=some-1) {
            int i=(k<<6)+Long.numberOfTrailingZeros(some);
            result.add(i%w,i/w);
        }
        return known=result;
    }

    /** Whether every alpha in this part is 0 or 1. */
    boolean binary(float u0,float v0,float u1,float v1) {
        if (partial==null) return true;
        if (!(u0>=0 && v0>=0 && u1<=1 && v1<=1)) return false;
        int x0=low(u0,w),x1=high(u1,w),y1=high(v1,h);
        for (int y=low(v0,h);y<y1;y++) for (int i=y*w+x0,end=y*w+x1;i<end;i=(i|63)+1) {
            long some=partial[i>>6]>>>i;
            if (end-i<64) some&=(1L<<end-i)-1;
            if (some!=0) return false;
        }
        return true;
    }

    // Borders between the images of an atlas are exact but for rounding.
    private static int low(float at,int size) { return (int)(at*size+.01f); }
    private static int high(float at,int size) { return Math.min(size,(int)Math.ceil(at*size-.01f)); }
}
