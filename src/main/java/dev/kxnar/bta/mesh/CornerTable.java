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
    private final int[] xyz=new int[4];
    private final int[] attributes=new int[16];

    // Each descriptor is [region position, dictionary word offset, shade, light].
    // The high bit marks a literal 4*28 byte group.
    Quads factor(ByteBuffer input,ByteBuffer out) {
        int size=input.remaining();
        if (size<168*4 || size>2097152 || size%168!=0 || input.position()!=0) return null;
        int n=size/168;
        Arrays.fill(slots,0);
        out.clear().position(16*n);
        for (int i=0,p=0;i<n;i++,p+=168) {
            if (!Quads.equal(input,p,p+84) || !Quads.equal(input,p+56,p+112)) return null;
            if (!encode(input,p,out,16*i)) {
                out.putInt(16*i,Integer.MIN_VALUE).putInt(16*i+4,out.position()/4);
                out.putLong(16*i+8,0);
                out.put(out.position(),input,p,84).position(out.position()+84);
                out.put(out.position(),input,p+140,28).position(out.position()+28);
            }
            if (out.position()>=n*112) return null;
        }
        byte[] bytes=new byte[out.position()];
        out.flip().get(bytes);
        return new Quads(bytes,n,false,true);
    }

    private static int integer(float f) {
        int v=(int)f;
        if (v<0 || v>1023 || Float.floatToRawIntBits(f)!=Float.floatToRawIntBits((float)v)) return -1;
        return v;
    }

    private boolean encode(ByteBuffer src,int pos,ByteBuffer out,int d) {
        int shades=0,levels=0,x=1023,y=1023,z=1023;
        for (int k=0;k<4;k++) {
            int v=pos+(k==3 ? 140 : 28*k);
            int a=integer(src.getFloat(v)),b=integer(src.getFloat(v+4)),c=integer(src.getFloat(v+8));
            if ((a|b|c)<0) return false;
            x=Math.min(x,a);
            y=Math.min(y,b);
            z=Math.min(z,c);
            xyz[k]=a|b<<10|c<<20;
            shades|=(src.get(v+26)&255)<<(8*k);
            levels|=(src.get(v+27)&255)<<(8*k);
            attributes[4*k]=src.getInt(v+12);
            attributes[4*k+1]=src.getShort(v+16)&65535;
            attributes[4*k+2]=src.getInt(v+18);
            attributes[4*k+3]=src.getInt(v+22);
        }
        int base=x|y<<10|z<<20;
        for (int k=0;k<4;k++) {
            int delta=xyz[k]-base;
            if ((delta&~0x100401)!=0) return false;
            attributes[4*k+1]|=(delta&1)<<16 | (delta>>10&1)<<17 | (delta>>20&1)<<18;
        }
        int hash=Arrays.hashCode(attributes);
        int index=(hash^(hash>>>16))&(slots.length-1);
        int found=slots[index];
        if (found==0 || !matches(out,found)) {
            slots[index]=found=out.position();
            for (int a:attributes) out.putInt(a);
        }
        out.putInt(d,base).putInt(d+4,found/4).putInt(d+8,shades).putInt(d+12,levels);
        return true;
    }

    private boolean matches(ByteBuffer out,int p) {
        for (int i=0;i<16;i++) if (attributes[i]!=out.getInt(p+4*i)) return false;
        return true;
    }

    static void restore(ByteBuffer src,ByteBuffer out,int count) {
        for (int i=0;i<count;i++) {
            int b=src.getInt(),f=src.getInt()*4,shades=src.getInt(),levels=src.getInt();
            for (int k=0;k<6;k++) {
                int v=Quads.corner(k);
                if (b<0) {
                    out.put(out.position(),src,f+v*28,28).position(out.position()+28);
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
