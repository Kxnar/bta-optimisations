package dev.kxnar.bta.mesh;

import java.nio.*;
import java.util.*;
import static dev.kxnar.bta.mesh.Section.*;

public final class ResidentTest {
    private static ByteBuffer bytes() { return ByteBuffer.allocate(2097152).order(ByteOrder.nativeOrder()); }

    private static Shape shape() {
        var faces=new ArrayList<Face>();
        for (int axis=0;axis<3;axis++) for (int high=0;high<2;high++) {
            int step=new int[]{1,Y,Z}[axis]*(high*2-1);
            var vertices=new ArrayList<Vertex>();
            for (int k=0;k<4;k++) {
                float u=k<2 ? 0 : 1,v=k==0 || k==3 ? 0 : 1;
                vertices.add(new Vertex(axis==0 ? high : u,axis==1 ? high : v,axis==2 ? high : axis==0 ? u : v,
                        u/32f,v/32f));
            }
            faces.add(new Face(step,axis==1 ? Z : Y,axis==0 ? Z : 1,(byte)0,(byte)127,(byte)0,vertices));
        }
        return new Shape(true,faces);
    }

    public static void run() {
        var free=new ResidentTerrain.Ranges(4096);
        var live=new TreeMap<Integer,Integer>();
        var random=new Random(0xc0ffee);
        for (int i=0;i<20000;i++) {
            int size=random.nextInt(1,129);
            int start=free.allocate(size);
            if (start!=-1) {
                var left=live.floorEntry(start);
                var right=live.ceilingEntry(start);
                assert left==null || left.getKey()+left.getValue()<=start;
                assert right==null || right.getKey()>=start+size;
                live.put(start,size);
            }
            if (start==-1 || random.nextBoolean()) {
                var gone=random.nextBoolean() ? live.pollFirstEntry() : live.pollLastEntry();
                if (gone!=null) free.release(gone.getKey(),gone.getValue());
            }
        }
        live.forEach(free::release);
        assert free.allocate(4096)==0 && free.allocate(1)==-1;
        ByteBuffer scratch=bytes(),expanded=bytes(),restored=bytes();
        byte[] cells=new byte[SIZE],lights=new byte[SIZE];
        for (int y=1;y<=16;y++) for (int z=1;z<=16;z++) Arrays.fill(cells,y*Y+z*Z+1,y*Y+z*Z+17,(byte)1);
        var lane=new MeshLane();
        Quads.Encoder encoder=new Quads.Encoder();
        for (int pass=0;pass<4;pass++) {
            if (pass==1) lights[17*Y+6*Z+7]=15;
            if (pass==2) cells[16*Y+6*Z+7]=0;
            if (pass==3) random.nextBytes(lights);
            Section input=new Section(-16,96,-512,true,cells,lights,new Shape[]{null,shape()});
            assert lane.whole(input);
            Quads packet=Quads.fromLane(lane,scratch);
            assert packet!=null && packet.cubes;
            int count=encoder.encode(packet,scratch,true);
            if (pass==0) {
                assert count==6 : count;
                assert packet.count==1536;
                int base=scratch.getInt(16)*4;
                for (int i=0;i<6;i++) assert Integer.bitCount(scratch.getInt(base+i*16+8))==8;
            } else assert count>6;
            int rectangles=encoder.encode(packet,scratch,true,true);
            ByteBuffer plain=bytes();
            assert encoder.encode(packet,plain,false)==packet.count;
            int base=4*scratch.getInt(16),path=4*scratch.getInt(20);
            if (pass==0) assert rectangles==6 && path!=0;
            for (int i=0;i<packet.count;i++) {
                int tile=path==0 ? i : scratch.getInt(path+4*i);
                int at=base+(tile&65535)*16;
                assert (tile&65535)<rectangles;
                assert scratch.getInt(at)+(tile>>>16)==plain.getInt(base+16*i);
                assert scratch.getInt(at+4)==plain.getInt(base+16*i+4);
                assert scratch.getInt(at+12)==plain.getInt(base+16*i+12);
            }
            int retained=encoder.encodeCompactCubes(packet,scratch,new int[2]);
            int header=scratch.getInt(12),records=16*(header&65535),indices=16*(header>>>16);
            if (pass==0) assert retained==6 && indices!=0;
            for (int i=0;i<packet.count;i++) {
                int tile=indices==0 ? i : scratch.getInt(indices+i*4);
                int at=records+(tile&65535)*(indices==0 ? 8 : 16);
                assert scratch.getInt(at)+(tile>>>16)==plain.getInt(base+i*16);
                assert scratch.getInt(at+4)==plain.getInt(base+i*16+4);
            }
            assert encoder.encodeGreedyCubes(packet,scratch)==count;
            lane.write(expanded.clear());
            packet.restore(restored);
            assert expanded.flip().mismatch(restored.flip())==-1;
            Quads factored=new CornerTable().factor(expanded,scratch);
            assert factored!=null && factored.table;
            factored.restore(restored);
            assert expanded.mismatch(restored.flip())==-1;
            // Mix an arbitrary displaced corner and a nonwhite asymmetric tint
            // into ordinary grids without losing duplicate triangle endpoints.
            expanded.putFloat(140,-0.0001f);
            expanded.putInt(152,0x79542abd);
            factored=new CornerTable().factor(expanded,scratch);
            assert factored!=null && factored.table;
            factored.restore(restored);
            assert expanded.mismatch(restored.flip())==-1;
            Quads raw=Quads.freeForm(expanded);
            assert raw!=null && !raw.cubes;
            raw.restore(restored);
            assert expanded.mismatch(restored.flip())==-1;
            expanded.put(84,(byte)~expanded.get(84));
            assert Quads.freeForm(expanded)==null;
        }
        System.out.println("Resident arena, negative regions, all six greedy planes, light breaks and exact corner restore passed");
    }
}
