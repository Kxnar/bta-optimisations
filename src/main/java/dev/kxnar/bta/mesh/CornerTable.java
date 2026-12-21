package dev.kxnar.bta.mesh;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Factor repeated live-model quads after all callbacks. Integer positions are
 * exact in a BTA region. Store each tile's lighting separately, and keep every
 * byte of all four normals, tint and UVs in the dictionary. Unknown geometry is
 * interleaved in place, never regrouped by material or by render pass.
 */
final class CornerTable {
    private final int[] slots=new int[2048];
    private final int[] slotGen=new int[2048];
    private final int[] xyz=new int[4];
    private final int[] attributes=new int[16];
    private int generation;
    private int minX,minY,minZ,maxX,maxY,maxZ,dirMask;
    private boolean boundsOk;

    // Each descriptor is [region position, uvec4 offset, shade, light].
    // The high bit marks a literal 7-uvec4 (112-byte) group: 3 uvec4 positions + 4 uvec4 attributes.
    Quads factor(ByteBuffer input,ByteBuffer out,int[] boundsOut) {
        int size=input.remaining();
        if (size<168*4 || size>2097152 || size%168!=0 || input.position()!=0) return null;
        int n=size/168;
        if (++generation==0) {
            Arrays.fill(slotGen,0);
            generation=1;
        }
        minX=minY=minZ=Integer.MAX_VALUE;
        maxX=maxY=maxZ=Integer.MIN_VALUE;
        dirMask=0;
        boundsOk=boundsOut!=null;
        int limit=n*112;
        out.clear().position(16*n);
        for (int i=0,p=0;i<n;i++,p+=168) {
            if (!Quads.equal(input,p,p+84) || !Quads.equal(input,p+56,p+112)) return null;
            if (!encode(input,p,out,16*i)) {
                int dst=out.position();
                if (dst+112>=limit) return null;
                out.putInt(16*i,Integer.MIN_VALUE).putInt(16*i+4,dst>>>4);
                out.putLong(16*i+8,0L);
                writeLiteral(input,p,out);
                if (boundsOk) {
                    dirMask|=64;
                    trackLiteralBounds(input,p);
                }
            } else if (out.position()>=limit) return null;
        }
        if (boundsOut!=null) {
            int dx=maxX-minX,dy=maxY-minY,dz=maxZ-minZ;
            if (boundsOk && minX>=0 && minX<=1023 && minY>=0 && minY<=511 && minZ>=0 && minZ<=1023
                    && dx>=0 && dx<=31 && dy>=0 && dy<=31 && dz>=0 && dz<=31) {
                boundsOut[0]=minX|(minY<<10)|(minZ<<19);
                boundsOut[1]=dx|(dy<<5)|(dz<<10)|(dirMask<<15)|(1<<22);
            } else {
                boundsOut[0]=boundsOut[1]=0;
            }
        }
        int total=out.position();
        byte[] bytes=new byte[total];
        out.flip().get(bytes);
        out.position(total);
        return new Quads(bytes,n,false,true);
    }

    Quads factor(ByteBuffer input,ByteBuffer out) { return factor(input,out,null); }

    private void trackLiteralBounds(ByteBuffer src,int pos) {
        for (int k=0;k<4;k++) {
            int v=pos+(k==3 ? 140 : 28*k);
            float fx=src.getFloat(v),fy=src.getFloat(v+4),fz=src.getFloat(v+8);
            if (!Float.isFinite(fx) || !Float.isFinite(fy) || !Float.isFinite(fz)) { boundsOk=false; return; }
            int x0=(int)Math.floor(fx),x1=(int)Math.ceil(fx);
            int y0=(int)Math.floor(fy),y1=(int)Math.ceil(fy);
            int z0=(int)Math.floor(fz),z1=(int)Math.ceil(fz);
            if (x0<minX) minX=x0; if (x1>maxX) maxX=x1;
            if (y0<minY) minY=y0; if (y1>maxY) maxY=y1;
            if (z0<minZ) minZ=z0; if (z1>maxZ) maxZ=z1;
        }
    }

    static void writeLiteral(ByteBuffer src,int pos,ByteBuffer out) {
        for (int k=0;k<4;k++) {
            int v=pos+(k==3 ? 140 : 28*k);
            out.putInt(src.getInt(v)).putInt(src.getInt(v+4)).putInt(src.getInt(v+8));
        }
        for (int k=0;k<4;k++) {
            int v=pos+(k==3 ? 140 : 28*k);
            int packed=(src.getShort(v+16)&65535) | ((src.getShort(v+26)&65535)<<16);
            out.putInt(src.getInt(v+12)).putInt(packed).putInt(src.getInt(v+18)).putInt(src.getInt(v+22));
        }
    }

    private static int integer(ByteBuffer src,int off) {
        int bits=src.getInt(off);
        if (bits==0) return 0;
        if (bits==Integer.MIN_VALUE) return -1;
        float f=Float.intBitsToFloat(bits);
        int v=(int)f;
        return (v&~1023)==0 && (float)v==f ? v : -1;
    }

    private boolean encode(ByteBuffer src,int pos,ByteBuffer out,int d) {
        int shades=0,levels=0,x=1023,y=1023,z=1023;
        for (int k=0;k<4;k++) {
            int v=pos+(k==3 ? 140 : 28*k);
            int a=integer(src,v),b=integer(src,v+4),c=integer(src,v+8);
            if ((a|b|c)<0) return false;
            if (a<x) x=a;
            if (b<y) y=b;
            if (c<z) z=c;
            xyz[k]=a|b<<10|c<<20;
            shades|=(src.get(v+26)&255)<<(8*k);
            levels|=(src.get(v+27)&255)<<(8*k);
            attributes[4*k]=src.getInt(v+12);
            attributes[4*k+1]=src.getShort(v+16)&65535;
            attributes[4*k+2]=src.getInt(v+18);
            attributes[4*k+3]=src.getInt(v+22);
        }
        int base=x|y<<10|z<<20;
        int bits=0,hash=1;
        for (int k=0;k<4;k++) {
            int delta=xyz[k]-base;
            if ((delta&~0x100401)!=0) return false;
            int corner=(delta&1) | (delta>>9&2) | (delta>>18&4);
            bits|=corner<<(3*k);
            int a1=attributes[4*k+1]|(corner<<16);
            attributes[4*k+1]=a1;
            hash=31*hash+attributes[4*k];
            hash=31*hash+a1;
            hash=31*hash+attributes[4*k+2];
            hash=31*hash+attributes[4*k+3];
        }
        int mask=slots.length-1;
        int index=(hash^(hash>>>16))&mask;
        int found=0,empty=-1;
        for (int probe=0;probe<4;probe++) {
            int slot=(index+probe)&mask;
            if (slotGen[slot]!=generation) {
                empty=slot;
                break;
            }
            int candidate=slots[slot];
            if (matches(out,candidate)) {
                found=candidate;
                break;
            }
        }
        int dir;
        if (found==0) {
            dir=Quads.Encoder.unitDirection(bits);
            int dirShift=dir<<19;
            found=out.position();
            int target=empty>=0 ? empty : index;
            slots[target]=found;
            slotGen[target]=generation;
            for (int k=0;k<4;k++) {
                out.putInt(attributes[4*k]).putInt(attributes[4*k+1]|dirShift)
                        .putInt(attributes[4*k+2]).putInt(attributes[4*k+3]);
            }
        } else {
            dir=(out.getInt(found+4)>>>19)&7;
        }
        if (boundsOk) {
            dirMask|=1<<dir;
            if (x<minX) minX=x; if (x+1>maxX) maxX=x+1;
            if (y<minY) minY=y; if (y+1>maxY) maxY=y+1;
            if (z<minZ) minZ=z; if (z+1>maxZ) maxZ=z+1;
        }
        out.putInt(d,base).putInt(d+4,found>>>4).putInt(d+8,shades).putInt(d+12,levels);
        return true;
    }

    private boolean matches(ByteBuffer out,int p) {
        int[] a=attributes;
        for (int k=0;k<4;k++) {
            int q=p+k*16,o=k*4;
            if (a[o]!=out.getInt(q) || a[o+1]!=(out.getInt(q+4)&0x7ffff)
                    || a[o+2]!=out.getInt(q+8) || a[o+3]!=out.getInt(q+12)) return false;
        }
        return true;
    }

    static void restore(ByteBuffer src,ByteBuffer out,int count) {
        for (int i=0;i<count;i++) {
            int b=src.getInt(),f=src.getInt()<<4,shades=src.getInt(),levels=src.getInt();
            for (int k=0;k<6;k++) {
                int v=Quads.corner(k);
                if (b<0) {
                    int pos=f+v*12,a=f+48+v*16;
                    int packed=src.getInt(a+4);
                    out.putInt(src.getInt(pos)).putInt(src.getInt(pos+4)).putInt(src.getInt(pos+8));
                    out.putInt(src.getInt(a)).putShort((short)packed).putInt(src.getInt(a+8))
                            .putInt(src.getInt(a+12)).putShort((short)(packed>>>16));
                    continue;
                }
                int p=f+v*16,a=src.getInt(p+4);
                out.putFloat((b&1023)+(a>>16&1)).putFloat((b>>10&1023)+(a>>17&1))
                        .putFloat((b>>20&1023)+(a>>18&1)).putInt(src.getInt(p)).putShort((short)a);
                out.putLong(src.getLong(p+8)).put((byte)(shades>>>(v*8))).put((byte)(levels>>>(v*8)));
            }
        }
    }
}
