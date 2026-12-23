package dev.kxnar.bta.vk;

import java.nio.ByteBuffer;

/** What the alpha of a texture's first level looks like, kept up to date with every upload. */
final class Cover {
    private final int w,h;
    // A bit per texel that is neither empty nor solid.
    private long[] partial;
    // And per texel that is not solid.
    private long[] holes;
    // Non-zero R|G (emissive) and non-zero R (colormask).
    private long[] rg,r;
    /** Who relies on what this looked like at some time. */
    private dev.kxnar.bta.mesh.Holes known;
    private dev.kxnar.bta.mesh.Holes knownEmissive,knownMask;
    /** Whether every alpha is 0 or 1, and whether all of them are 1. */
    boolean binary=true,solid=true;

    Cover(int w,int h) {
        this.w=w;
        this.h=h;
    }

    /** Four bytes per texel, alpha last. */
    void put(int x,int y,int width,int height,ByteBuffer data) {
        int basePos=data.position();
        int total=w*h+63>>6;
        for (int row=0,j=basePos;row<height;row++) {
            int ry=y+row,at=ry*w+x;
            for (int col=x,i=at,end=at+width;i<end;i++,col++,j+=4) {
                byte rv=data.get(j),gv=data.get(j+1),a=data.get(j+3);
                int wi=i>>6;
                long bit=1L<<i;
                if (rv!=0) {
                    if (r==null) r=new long[total];
                    r[wi]|=bit;
                    if (knownMask!=null && !knownMask.maskAt(col,ry)) knownMask.stale=true;
                } else if (r!=null) r[wi]&=~bit;
                if ((rv|gv)!=0) {
                    if (rg==null) rg=new long[total];
                    rg[wi]|=bit;
                    if (knownEmissive!=null && !knownEmissive.emissiveAt(col,ry)) knownEmissive.stale=true;
                } else if (rg!=null) rg[wi]&=~bit;
                if (a!=-1) {
                    if (holes==null) holes=new long[total];
                    holes[wi]|=bit;
                    if (known!=null && !known.at(col,ry)) known.stale=true;
                } else if (holes!=null) holes[wi]&=~bit;
                if (a==0 || a==-1) {
                    solid&=a!=0;
                    if (partial!=null) partial[wi]&=~bit;
                    continue;
                }
                binary=solid=false;
                if (partial==null) partial=new long[total];
                partial[wi]|=bit;
            }
        }
    }

    /** Where the holes are now, plus emissive and colour-mask layers if given. */
    dev.kxnar.bta.mesh.Holes holes(Cover emissive,Cover mask) {
        var result=new dev.kxnar.bta.mesh.Holes(w,h);
        if (holes!=null) for (int k=0;k<holes.length;k++) for (long some=holes[k];some!=0;some&=some-1) {
            int i=(k<<6)+Long.numberOfTrailingZeros(some);
            result.add(i%w,i/w);
        }
        if (emissive!=null && emissive.w==w && emissive.h==h) {
            if (emissive.rg!=null) for (int k=0;k<emissive.rg.length;k++) for (long some=emissive.rg[k];some!=0;some&=some-1) {
                int i=(k<<6)+Long.numberOfTrailingZeros(some);
                result.addEmissive(i%w,i/w);
            }
            emissive.knownEmissive=result;
        } else result.markAllEmissive();
        if (mask!=null && mask.w==w && mask.h==h) {
            if (mask.r!=null) for (int k=0;k<mask.r.length;k++) for (long some=mask.r[k];some!=0;some&=some-1) {
                int i=(k<<6)+Long.numberOfTrailingZeros(some);
                result.addMask(i%w,i/w);
            }
            mask.knownMask=result;
        } else result.markAllMask();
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
