package dev.kxnar.bta.mesh;

import java.nio.*;
import java.util.Arrays;

/**
 * Turns finished quads into the words that the terrain shader reads. One per thread.
 *
 * Cube sections hold 8 bytes per quad and one template per face of each block.
 * Everything else holds 16 bytes per quad: block position, template, shade and
 * light. A template is four corners relative to the block with tint, normal and
 * UV, shared by every quad that repeats it. All values are the bits BTA would
 * have uploaded. Positions are only split into block and offset where adding
 * them again returns the same float.
 */
final class PacketEncoder {
    private static final int BIAS=16,TEMPLATE=128;
    private ByteBuffer words=ByteBuffer.allocateDirect(1<<18).order(ByteOrder.nativeOrder());
    private int[] quads=new int[4*1024];
    private byte[] facing=new byte[1024];
    private final int[] next=new int[Facing.COUNT];
    private final int[] slots=new int[2048],stamps=new int[2048];
    private int stamp;
    private byte[] faces=new byte[1024];
    private final int[] corners=new int[32];
    private final float[] shape=new float[12];
    private final long[] taken=new long[4];

    private void room(int bytes) {
        if (words.capacity()<bytes) words=ByteBuffer.allocateDirect(Math.max(bytes,words.capacity()*2)).order(ByteOrder.nativeOrder());
        words.clear();
    }

    private void count(int n) {
        if (quads.length>=n*4) return;
        int size=Math.max(n,quads.length/2);
        quads=new int[size*4];
        facing=new byte[size];
    }

    private Packet finish(int size,int n,int flags,int[] starts,byte[] box,boolean flat) {
        byte[] data=new byte[size];
        words.get(0,data);
        return new Packet(data,size,n,flags,starts,box,false,flat);
    }

    /** Turns counts per facing in {@link #next} into starts, and leaves next pointing at each run. */
    private int[] runs(int n) {
        int[] starts=new int[Facing.COUNT+1];
        int at=0;
        for (int i=0;i<Facing.COUNT;i++) {
            int size=next[i];
            starts[i]=next[i]=at;
            at+=size;
        }
        if (at!=n) throw new IllegalStateException("incomplete face stream");
        starts[Facing.COUNT]=n;
        return starts;
    }

    /** Null if a face is not one side of a unit cube. */
    Packet cubes(MeshLane lane) {
        int n=lane.size()/168;
        Section section=lane.section();
        Section.Shape[] shapes=section.shapes();
        int header=16+(shapes.length-1)*6*64;
        room(header+n*8+8);
        ByteBuffer out=words;
        out.putInt(section.originX()).putInt(section.originY()).putInt(section.originZ()).putInt(header>>4);
        if (faces.length<shapes.length*8) faces=new byte[shapes.length*8];
        for (int s=1;s<shapes.length;s++) {
            var shape=shapes[s];
            if (shape==null || shape.faces().size()!=6) return null;
            for (int f=0;f<6;f++) {
                var face=shape.faces().get(f);
                int bits=0;
                for (int i=0;i<4;i++) {
                    var v=face.corners().get(i);
                    if ((v.x()!=0 && v.x()!=1) || (v.y()!=0 && v.y()!=1) || (v.z()!=0 && v.z()!=1)) return null;
                    bits|=((int)v.x() | (int)v.y()<<1 | (int)v.z()<<2)<<(3*i);
                    this.shape[3*i]=v.x();
                    this.shape[3*i+1]=v.y();
                    this.shape[3*i+2]=v.z();
                }
                faces[s<<3|f]=(byte)Facing.RANK[Facing.of(this.shape)];
                int normal=(face.nx()&255) | (face.ny()&255)<<8 | (face.nz()&255)<<16;
                for (int i=0;i<4;i++) {
                    var v=face.corners().get(i);
                    out.putFloat(v.u()).putFloat(v.v()).putInt(bits).putInt(normal);
                }
            }
        }
        Arrays.fill(next,0);
        int[] box={16,16,16,0,0,0};
        lane.each((x,y,z,palette,face,length,shades,lights)->{
            next[faces[palette<<3|face]]+=length;
            box[0]=Math.min(box[0],x);
            box[1]=Math.min(box[1],y);
            box[2]=Math.min(box[2],z);
            box[3]=Math.max(box[3],x+length);
            box[4]=Math.max(box[4],y+1);
            box[5]=Math.max(box[5],z+1);
        });
        int[] starts=runs(n);
        lane.each((x,y,z,palette,face,length,shades,lights)->{
            int run=faces[palette<<3|face],at=header+next[run]*8;
            next[run]+=length;
            int key=x | z<<4 | y<<8 | palette<<12 | face<<20 | shades<<23;
            for (int i=0;i<length;i++,at+=8) words.putInt(at,key+i).putInt(at+4,lights);
        });
        int size=header+n*8;
        if ((n&1)!=0) {
            words.putLong(size,0);
            size+=8;
        }
        var bytes=new byte[6];
        for (int i=0;i<6;i++) bytes[i]=(byte)box[i];
        return finish(size,n,0,starts,bytes,false);
    }

    /**
     * Any quads, as pairs of triangles over corners 0 1 2 and 0 2 3.
     * @param sort group quads by facing. Translucent quads have to keep their order.
     */
    Packet vertices(ByteBuffer in,int originX,int originY,int originZ,boolean sort) {
        int n=in.remaining()/168;
        if (in.remaining()%168!=0 || in.position()!=0) throw new IllegalArgumentException("not a list of quads");
        count(n);
        // Worst case is one template for every quad.
        room(n*(16+TEMPLATE));
        if (++stamp==0) {
            Arrays.fill(stamps,0);
            stamp=1;
        }
        Arrays.fill(next,0);
        int templates=n*16,end=templates;
        float x0=Float.POSITIVE_INFINITY,y0=x0,z0=x0,x1=-x0,y1=x1,z1=x1;
        int[] c=corners;
        for (int q=0,p=0;q<n;q++,p+=168) {
            if (!same(in,p,p+84) || !same(in,p+56,p+112)) throw new IllegalArgumentException("not a quad");
            float mx=in.getFloat(p),my=in.getFloat(p+4),mz=in.getFloat(p+8);
            for (int k=0;k<4;k++) {
                int v=p+(k==3?140:28*k);
                float x=in.getFloat(v),y=in.getFloat(v+4),z=in.getFloat(v+8);
                shape[3*k]=x;
                shape[3*k+1]=y;
                shape[3*k+2]=z;
                mx=Math.min(mx,x);
                my=Math.min(my,y);
                mz=Math.min(mz,z);
                x0=Math.min(x0,x); x1=Math.max(x1,x);
                y0=Math.min(y0,y); y1=Math.max(y1,y);
                z0=Math.min(z0,z); z1=Math.max(z1,z);
            }
            int bx=block(0,mx),by=block(1,my),bz=block(2,mz);
            int shades=0,lights=0,hash=0;
            for (int k=0;k<4;k++) {
                int v=p+(k==3?140:28*k),o=8*k;
                // Colour in three bytes, normal in three bytes, then UV.
                c[o]=Float.floatToRawIntBits(shape[3*k]-bx);
                c[o+1]=Float.floatToRawIntBits(shape[3*k+1]-by);
                c[o+2]=Float.floatToRawIntBits(shape[3*k+2]-bz);
                c[o+3]=in.getInt(v+12);
                c[o+4]=in.getShort(v+16)&65535;
                c[o+5]=in.getInt(v+18);
                c[o+6]=in.getInt(v+22);
                c[o+7]=0;
                shades|=(in.get(v+26)&255)<<(8*k);
                lights|=(in.get(v+27)&255)<<(8*k);
                for (int i=0;i<7;i++) hash=31*hash+c[o+i];
            }
            hash*=0x9e3779b9;
            int slot=hash>>>21,at=-1;
            for (int probe=0;probe<6;probe++,slot=slot+1&2047) {
                if (stamps[slot]!=stamp) {
                    stamps[slot]=stamp;
                    at=slots[slot]=end;
                    break;
                }
                if (matches(slots[slot])) {
                    at=slots[slot];
                    break;
                }
            }
            if (at<0) at=end;
            if (at==end) {
                c[7]=sort?Facing.RANK[Facing.of(shape)]:0;
                for (int i=0;i<32;i++) words.putInt(end+4*i,c[i]);
                end+=TEMPLATE;
            }
            int run=words.getInt(at+28);
            facing[q]=(byte)run;
            next[run]++;
            quads[4*q]=bx+BIAS | by+BIAS<<10 | bz+BIAS<<20;
            quads[4*q+1]=at>>4;
            quads[4*q+2]=shades;
            quads[4*q+3]=lights;
        }
        int[] starts=null;
        if (sort) starts=runs(n);
        else next[0]=0;
        for (int q=0;q<n;q++) {
            int at=next[facing[q]]++*16;
            words.putInt(at,quads[4*q]).putInt(at+4,quads[4*q+1]).putInt(at+8,quads[4*q+2]).putInt(at+12,quads[4*q+3]);
        }
        byte[] box={low(x0-originX),low(y0-originY),low(z0-originZ),high(x1-originX),high(y1-originY),high(z1-originZ)};
        for (byte b:box) if (b==Byte.MIN_VALUE) box=null;
        return finish(end,n,Packet.TABLE,starts,box,!sort && y0==y1 && y0>=originY && y0<=originY+16 && spread(in,n,originX,originZ));
    }

    /** Whether each quad has one of the section's 16 by 16 columns for itself. */
    private boolean spread(ByteBuffer in,int n,int originX,int originZ) {
        if (n>256) return false;
        Arrays.fill(taken,0);
        for (int p=0;p<n*168;p+=168) {
            float x0=16,z0=16,x1=0,z1=0;
            for (int v=p;v<p+168;v+=28) {
                float x=in.getFloat(v)-originX,z=in.getFloat(v+8)-originZ;
                x0=Math.min(x0,x); x1=Math.max(x1,x);
                z0=Math.min(z0,z); z1=Math.max(z1,z);
            }
            int x=(int)x0,z=(int)z0,cell=x|z<<4;
            if (x0<0 || z0<0 || x>15 || z>15 || x1>x+1 || z1>z+1 || (taken[cell>>6]>>>cell&1)!=0) return false;
            taken[cell>>6]|=1L<<cell;
        }
        return true;
    }

    // A hair across the border, as with overlays, is not worth a neighbour's test.
    private static byte low(float v) { return clamp((int)Math.floor(v+1/32f)); }
    private static byte high(float v) { return clamp((int)Math.ceil(v-1/32f)); }
    private static byte clamp(int v) { return v<-100 || v>100?Byte.MIN_VALUE:(byte)v; }

    private int block(int axis,float least) {
        int b=(int)Math.floor(least);
        if (b<-BIAS || b>=1024-BIAS) return 0;
        for (int k=0;k<4;k++) {
            float v=shape[3*k+axis],offset=v-b;
            if (b+offset!=v) return 0;
        }
        return b;
    }

    private boolean matches(int at) {
        // Word 7 is the facing, which follows from the rest.
        for (int i=0;i<32;i++) if (i!=7 && words.getInt(at+4*i)!=corners[i]) return false;
        return true;
    }

    private static boolean same(ByteBuffer b,int a,int c) {
        return b.getLong(a)==b.getLong(c) && b.getLong(a+8)==b.getLong(c+8)
                && b.getLong(a+16)==b.getLong(c+16) && b.getInt(a+24)==b.getInt(c+24);
    }

    /** The vertices a packet draws, for comparison with BTA's own. */
    static void restore(Packet packet,ByteBuffer out) {
        var in=ByteBuffer.wrap(packet.data).order(ByteOrder.nativeOrder());
        for (int q=0;q<packet.quads;q++) for (int i=0;i<6;i++) {
            int k=i<3?i:i==3?0:i-2;
            if ((packet.flags&Packet.TABLE)!=0) {
                int block=in.getInt(q*16),at=in.getInt(q*16+4)*16+k*32;
                out.putFloat((block&1023)-BIAS+in.getFloat(at)).putFloat((block>>10&1023)-BIAS+in.getFloat(at+4))
                        .putFloat((block>>20&1023)-BIAS+in.getFloat(at+8)).putInt(in.getInt(at+12))
                        .putShort((short)in.getInt(at+16)).putInt(in.getInt(at+20)).putInt(in.getInt(at+24))
                        .put((byte)(in.getInt(q*16+8)>>>8*k)).put((byte)(in.getInt(q*16+12)>>>8*k));
            } else {
                int at=in.getInt(12)*16+q*8,key=in.getInt(at);
                int face=16+((key>>12&255)-1)*384+(key>>20&7)*64+k*16;
                int corner=in.getInt(face+8)>>>3*k,normal=in.getInt(face+12);
                out.putFloat(in.getInt(0)+(key&15)+(corner&1)).putFloat(in.getInt(4)+(key>>8&15)+(corner>>1&1))
                        .putFloat(in.getInt(8)+(key>>4&15)+(corner>>2&1)).putInt(0xffffff | normal<<24)
                        .putShort((short)(normal>>>8)).putInt(in.getInt(face)).putInt(in.getInt(face+4))
                        .put((byte)((1+(key>>>23+2*k&3))*255/4)).put((byte)(in.getInt(at+4)>>>8*k));
            }
        }
    }
}
