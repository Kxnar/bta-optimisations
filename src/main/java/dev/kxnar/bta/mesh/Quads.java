package dev.kxnar.bta.mesh;

import java.nio.*;
import java.util.Arrays;

/**
 * CPU copy for a cold switch back to the stock program. Cube packets have a palette
 * of exact float UVs and signed normals. Free-form quads retain all four 28-byte
 * corners in BTA order, including per-corner tint, lighting, displacement and flow.
 */
final class Quads {
    final byte[] source;
    final int count;
    final boolean cubes,table;

    Quads(byte[] source,int count,boolean cubes,boolean table) {
        this.table=table;
        this.source=source;
        this.count=count;
        this.cubes=cubes;
    }

    static Quads fromLane(MeshLane lane,ByteBuffer scratch) {
        if (!lane.transfer(scratch.clear())) return null;
        byte[] data=new byte[scratch.position()];
        scratch.flip().get(data);
        return new Quads(data,lane.size()/168,true,false);
    }

    static Quads freeForm(ByteBuffer input) {
        int size=input.remaining();
        if (size==0 || size%168!=0 || size>2097152) return null;
        int count=size/168;
        byte[] data=new byte[count*112];
        for (int i=0,p=input.position();i<count;i++,p+=168) {
            if (!equal(input,p,p+84) || !equal(input,p+56,p+112)) return null;
            input.get(p,data,112*i,84);
            input.get(p+140,data,112*i+84,28);
        }
        return new Quads(data,count,false,false);
    }

    static boolean equal(ByteBuffer b,int a,int c) {
        return b.getLong(a)==b.getLong(c) && b.getLong(a+8)==b.getLong(c+8)
                && b.getLong(a+16)==b.getLong(c+16) && b.getInt(a+24)==b.getInt(c+24);
    }

    private static int template(int face) {
        return 6+60*((face>>>12&255)-1)+10*(face>>>20&7);
    }

    private ByteBuffer words() { return ByteBuffer.wrap(source).order(ByteOrder.nativeOrder()); }

    // Only validated cubes have a guaranteed section-sized bounding box.
    int bounds() {
        if (!cubes) return 0;
        ByteBuffer b=words();
        return 1+(b.getInt() | b.getInt()<<10 | b.getInt()<<20);
    }

    void restore(ByteBuffer out) {
        out.clear();
        if (table) {
            CornerTable.restore(words(),out,count);
            return;
        }
        if (!cubes) {
            for (int p=0;p<source.length;p+=112)
                out.put(source,p,84).put(source,p,28).put(source,p+56,56);
            return;
        }
        ByteBuffer b=words();
        int x=b.getInt(),y=b.getInt(),z=b.getInt(),records=b.getInt(),base=b.getInt();
        b.position(base*4);
        for (int i=0;i<records;i++) {
            int face=b.getInt(),upper=b.getInt();
            b.getInt();
            int f=4*template(face),bits=b.getInt(f+32),normal=b.getInt(f+36);
            int length=face<0 ? 1+(upper>>>8&15) : 1;
            for (int j=0;j<length;j++) {
                for (int k=0;k<6;k++) {
                    int corner=corner(k),v=bits>>>(3*corner);
                    out.putFloat(x+(face&15)+j+(v&1)).putFloat(y+(face>>>8&15)+(v>>>1&1))
                            .putFloat(z+(face>>>4&15)+(v>>>2&1));
                    out.putInt(0xffffff | normal<<24).putShort((short)(normal>>>8));
                    out.putLong(b.getLong(f+8*corner));
                    out.put((byte)((1+(face>>>(23+2*corner)&3))*255/4));
                    out.put((byte)(upper>>>(face<0 ? 0 : corner*8)));
                }
            }
        }
    }

    static int corner(int i) { return i<3 ? i : i==3 ? 0 : i-2; }

    /** Scratch shared by successive builds, including the six independent plane masks. */
    static final class Encoder {
        private final long[] mask=new long[6*4096];
        private final int[] used=new int[6*4096];
        private final int[] original=new int[6*4096],tiles=new int[6*4096];
        private final byte[] templateDir=new byte[256*6];
        private int cells;

        int encode(Quads packet,ByteBuffer out,boolean greedy) {
            return encode(packet,out,greedy,false);
        }

        // A long triangle changes fixed-function interpolation even with exact UV
        // gradients. The parity mode retains the same rectangle and a four-byte
        // path from each original triangle pair to its rectangle and tile offset.
        int encode(Quads packet,ByteBuffer out,boolean greedy,boolean preserveTiles) {
            out.clear();
            if (!packet.cubes) {
                out.put(packet.source);
                return packet.count;
            }
            ByteBuffer b=packet.words();
            int start=b.getInt(16)*4;
            out.put(packet.source,0,start);
            b.position(start);
            int n=0,ordinal=0;
            while (b.hasRemaining()) {
                int face=b.getInt(),lights=b.getInt();
                b.getInt();
                int length=1;
                if (face<0) {
                    length+=lights>>>8&15;
                    lights=(lights&255)*0x01010101;
                }
                int dir=greedy && face<0 ? direction(b,4*template(face)) : -1;
                for (int j=0;j<length;j++) {
                    int key=(face&Integer.MAX_VALUE)+j;
                    if (dir<0) {
                        if (preserveTiles) tiles[ordinal]=n;
                        write(out,key,lights,0);
                        n++;
                    } else {
                        int index=dir*4096+(key&4095);
                        if (mask[index]!=0) {
                            clear();
                            return encode(packet,out,false);
                        }
                        if (preserveTiles) original[index]=ordinal;
                        used[cells++]=index;
                        mask[index]=(long)lights<<32 | (key&0x7ffff000);
                    }
                    ordinal++;
                }
            }
            for (int k=0;k<cells;k++) {
                int i=used[k];
                long material=mask[i];
                if (material==0) continue;
                int axis=(i>>12)/2;
                int a=axis==0 ? 16 : 1, bStep=axis==1 ? 16 : 256;
                int width=1,height=1;
                int right=16-(i/a&15),bottom=16-(i/bStep&15);
                while (width<right && mask[i+width*a]==material) width++;
                outer: while (height<bottom) {
                    int row=i+height*bStep;
                    for (int u=0;u<width;u++) if (mask[row+u*a]!=material) break outer;
                    height++;
                }
                for (int v=0;v<height;v++) for (int u=0;u<width;u++) {
                    int delta=v*bStep+u*a;
                    if (preserveTiles) tiles[original[i+delta]]=n | delta<<16;
                    mask[i+delta]=0;
                }
                write(out,(int)material | i&4095,(int)(material>>>32),(width-1)*a+(height-1)*bStep);
                n++;
            }
            cells=0;
            if (ordinal!=packet.count) throw new IllegalStateException("incomplete face stream");
            if (preserveTiles) {
                if (n*4+ordinal>=ordinal*4) return encode(packet,out,false);
                out.putInt(20,out.position()/4);
                for (int i=0;i<ordinal;i++) out.putInt(tiles[i]);
            }
            out.putInt(12,n);
            return n;
        }

        private void clear() {
            Arrays.fill(mask,0);
            cells=0;
        }

        private static void write(ByteBuffer out,int face,int lights,int scale) {
            out.putInt(face).putInt(lights).putInt(scale).putInt(template(face));
        }

        // Determine outward geometric axis direction (0=-X,1=+X,2=-Y,3=+Y,4=-Z,5=+Z,6=other)
        // from the 4 unit corners packed in 12-bit 'bits'.
        static int unitDirection(int bits) {
            int x0=bits&1,y0=(bits>>>1)&1,z0=(bits>>>2)&1;
            int x1=(bits>>>3)&1,y1=(bits>>>4)&1,z1=(bits>>>5)&1;
            int x2=(bits>>>6)&1,y2=(bits>>>7)&1,z2=(bits>>>8)&1;
            int x3=(bits>>>9)&1,y3=(bits>>>10)&1,z3=(bits>>>11)&1;
            int ux=x1-x0,uy=y1-y0,uz=z1-z0;
            int vx=x2-x0,vy=y2-y0,vz=z2-z0;
            int nx=uy*vz-uz*vy,ny=uz*vx-ux*vz,nz=ux*vy-uy*vx;
            int wx=x3-x0,wy=y3-y0,wz=z3-z0;
            int nx2=vy*wz-vz*wy,ny2=vz*wx-vx*wz,nz2=vx*wy-vy*wx;
            if (nx!=nx2 || ny!=ny2 || nz!=nz2) return 6;
            if (nx!=0 && ny==0 && nz==0) return nx<0 ? 0 : 1;
            if (ny!=0 && nx==0 && nz==0) return ny<0 ? 2 : 3;
            if (nz!=0 && nx==0 && ny==0) return nz<0 ? 4 : 5;
            return 6;
        }

        // Compact 16-byte-aligned GPU cube layout in exact original quad order.
        // Packs 3-bit outward face direction in bits 24..26 of tmpl.w and writes
        // [minPacked, extentDir] into boundsOut when non-null.
        int encodeCompactCubes(Quads packet,ByteBuffer out,int[] boundsOut) {
            out.clear();
            ByteBuffer b=packet.words();
            int x=b.getInt(0),y=b.getInt(4),z=b.getInt(8),records=b.getInt(12),start=b.getInt(16);
            int paletteCount=(start-6)/60;
            int quadStart4=1+paletteCount*24;
            out.putInt(x).putInt(y).putInt(z).putInt(quadStart4);
            for (int p=0;p<paletteCount;p++) {
                int pBase=4*(6+60*p);
                for (int f=0;f<6;f++) {
                    int fBase=pBase+40*f;
                    int bits=b.getInt(fBase+32),normal=b.getInt(fBase+36)&0xffffff;
                    int d=unitDirection(bits);
                    templateDir[p*6+f]=(byte)d;
                    int packedNormal=normal|(d<<24);
                    for (int k=0;k<4;k++) {
                        out.putInt(b.getInt(fBase+8*k)).putInt(b.getInt(fBase+8*k+4)).putInt(bits).putInt(packedNormal);
                    }
                }
            }
            b.position(start*4);
            int ordinal=0,dirMask=0;
            int minX=Integer.MAX_VALUE,minY=Integer.MAX_VALUE,minZ=Integer.MAX_VALUE;
            int maxX=Integer.MIN_VALUE,maxY=Integer.MIN_VALUE,maxZ=Integer.MIN_VALUE;
            for (int r=0;r<records;r++) {
                int face=b.getInt(),lights=b.getInt();
                b.getInt();
                int length=1;
                if (face<0) {
                    length+=lights>>>8&15;
                    lights=(lights&255)*0x01010101;
                }
                int key=face&Integer.MAX_VALUE;
                if (boundsOut!=null) {
                    int pal=((key>>>12)&255)-1,fi=(key>>>20)&7;
                    dirMask|=1<<templateDir[pal*6+fi];
                    int lx=key&15,ly=(key>>>8)&15,lz=(key>>>4)&15;
                    if (lx<minX) minX=lx;
                    if (lx+length>maxX) maxX=lx+length;
                    if (ly<minY) minY=ly;
                    if (ly+1>maxY) maxY=ly+1;
                    if (lz<minZ) minZ=lz;
                    if (lz+1>maxZ) maxZ=lz+1;
                }
                for (int j=0;j<length;j++) {
                    out.putInt(key+j).putInt(lights);
                    ordinal++;
                }
            }
            if (ordinal!=packet.count) throw new IllegalStateException("incomplete face stream");
            if ((ordinal&1)!=0) out.putLong(0L);
            if (boundsOut!=null) {
                int bx=x+minX,by=y+minY,bz=z+minZ;
                int dx=maxX-minX,dy=maxY-minY,dz=maxZ-minZ;
                if (ordinal>0 && bx>=0 && bx<=1023 && by>=0 && by<=511 && bz>=0 && bz<=1023
                        && dx>=0 && dx<=31 && dy>=0 && dy<=31 && dz>=0 && dz<=31) {
                    boundsOut[0]=bx|(by<<10)|(bz<<19);
                    boundsOut[1]=dx|(dy<<5)|(dz<<10)|(dirMask<<15)|(1<<22);
                } else {
                    boundsOut[0]=boundsOut[1]=0;
                }
            }
            return ordinal;
        }

        // Isolated --greedy path on the same uvec4 template layout: 1 uvec4 per merged rectangle.
        int encodeGreedyCubes(Quads packet,ByteBuffer out) {
            out.clear();
            ByteBuffer b=packet.words();
            int x=b.getInt(0),y=b.getInt(4),z=b.getInt(8),start=b.getInt(16);
            int paletteCount=(start-6)/60;
            int quadStart4=1+paletteCount*24;
            out.putInt(x).putInt(y).putInt(z).putInt(quadStart4);
            for (int p=0;p<paletteCount;p++) {
                int pBase=4*(6+60*p);
                for (int f=0;f<6;f++) {
                    int fBase=pBase+40*f;
                    int bits=b.getInt(fBase+32),normal=b.getInt(fBase+36);
                    for (int k=0;k<4;k++) {
                        out.putInt(b.getInt(fBase+8*k)).putInt(b.getInt(fBase+8*k+4)).putInt(bits).putInt(normal);
                    }
                }
            }
            b.position(start*4);
            int n=0,ordinal=0;
            while (b.hasRemaining()) {
                int face=b.getInt(),lights=b.getInt();
                b.getInt();
                int length=1;
                if (face<0) {
                    length+=lights>>>8&15;
                    lights=(lights&255)*0x01010101;
                }
                int dir=face<0 ? direction(b,4*template(face)) : -1;
                for (int j=0;j<length;j++) {
                    int key=(face&Integer.MAX_VALUE)+j;
                    if (dir<0) {
                        out.putInt(key).putInt(lights).putInt(0).putInt(0);
                        n++;
                    } else {
                        int index=dir*4096+(key&4095);
                        if (mask[index]!=0) {
                            clear();
                            return encodeGreedyFallback(packet,out);
                        }
                        used[cells++]=index;
                        mask[index]=(long)lights<<32 | (key&0x7ffff000);
                    }
                    ordinal++;
                }
            }
            for (int k=0;k<cells;k++) {
                int i=used[k];
                long material=mask[i];
                if (material==0) continue;
                int axis=(i>>12)/2;
                int a=axis==0 ? 16 : 1, bStep=axis==1 ? 16 : 256;
                int width=1,height=1;
                int right=16-(i/a&15),bottom=16-(i/bStep&15);
                while (width<right && mask[i+width*a]==material) width++;
                outer: while (height<bottom) {
                    int row=i+height*bStep;
                    for (int u=0;u<width;u++) if (mask[row+u*a]!=material) break outer;
                    height++;
                }
                for (int v=0;v<height;v++) for (int u=0;u<width;u++) mask[i+v*bStep+u*a]=0;
                out.putInt((int)material | i&4095).putInt((int)(material>>>32))
                        .putInt((width-1)*a+(height-1)*bStep).putInt(0);
                n++;
            }
            cells=0;
            if (ordinal!=packet.count) throw new IllegalStateException("incomplete face stream");
            return n;
        }

        private int encodeGreedyFallback(Quads packet,ByteBuffer out) {
            out.clear();
            ByteBuffer b=packet.words();
            int x=b.getInt(0),y=b.getInt(4),z=b.getInt(8),records=b.getInt(12),start=b.getInt(16);
            int paletteCount=(start-6)/60;
            out.putInt(x).putInt(y).putInt(z).putInt(1+paletteCount*24);
            for (int p=0;p<paletteCount;p++) {
                int pBase=4*(6+60*p);
                for (int f=0;f<6;f++) {
                    int fBase=pBase+40*f;
                    int bits=b.getInt(fBase+32),normal=b.getInt(fBase+36);
                    for (int k=0;k<4;k++)
                        out.putInt(b.getInt(fBase+8*k)).putInt(b.getInt(fBase+8*k+4)).putInt(bits).putInt(normal);
                }
            }
            b.position(start*4);
            int ordinal=0;
            for (int r=0;r<records;r++) {
                int face=b.getInt(),lights=b.getInt();
                b.getInt();
                int length=1;
                if (face<0) {
                    length+=lights>>>8&15;
                    lights=(lights&255)*0x01010101;
                }
                int key=face&Integer.MAX_VALUE;
                for (int j=0;j<length;j++) {
                    out.putInt(key+j).putInt(lights).putInt(0).putInt(0);
                    ordinal++;
                }
            }
            return ordinal;
        }

        // Pack 112-byte free-form quads into 7-uvec4 (112-byte) GPU-aligned groups: 3 uvec4 positions + 4 uvec4 attributes.
        static int encodeFreeForm(Quads packet,ByteBuffer out) {
            out.clear();
            ByteBuffer src=packet.words();
            for (int i=0,p=0;i<packet.count;i++,p+=112) {
                for (int k=0;k<4;k++) {
                    int v=p+28*k;
                    out.putInt(src.getInt(v)).putInt(src.getInt(v+4)).putInt(src.getInt(v+8));
                }
                for (int k=0;k<4;k++) {
                    int v=p+28*k;
                    int packed=(src.getShort(v+16)&65535) | ((src.getShort(v+26)&65535)<<16);
                    out.putInt(src.getInt(v+12)).putInt(packed).putInt(src.getInt(v+18)).putInt(src.getInt(v+22));
                }
            }
            return packet.count;
        }

        // A constant coordinate, rectangular UVs and the two unit tangent axes.
        // Tint is fixed white by Cubes.template. No material equivalence by atlas layer.
        private static int direction(ByteBuffer b,int f) {
            int bits=b.getInt(f+32);
            int a=bits&7,c=bits>>>6&7;
            int u=(bits>>>9&7)^a,v=(bits>>>3&7)^a;
            if (Integer.bitCount(u)!=1 || Integer.bitCount(v)!=1 || u==v || (a^u^v)!=c) return -1;
            if (b.getInt(f)!=b.getInt(f+8) || b.getInt(f+16)!=b.getInt(f+24)
                    || b.getInt(f+4)!=b.getInt(f+28) || b.getInt(f+12)!=b.getInt(f+20)) return -1;
            int fixed=7^u^v;
            int axis=fixed==1 ? 0 : fixed==2 ? 1 : 2;
            return 2*axis+((a&fixed)==0 ? 0 : 1);
        }
    }
}
