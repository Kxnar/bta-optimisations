package dev.kxnar.bta.mesh;

import java.nio.*;
import java.util.TreeMap;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;

/**
 * Preserve BTA's logical region offsets, including reuse and relocation. A
 * packet fits wholly inside its original entry. No second GPU arena or mirror
 * is needed. Only the verification run retains a CPU oracle for VBO probes.
 */
public final class TerrainPackets {
    public static final boolean ENABLED=Backend.DIRECT && Boolean.getBoolean("btaopt.vulkanPackets");
    public static final boolean COMPUTE=ENABLED && Boolean.getBoolean("btaopt.vulkanCull");
    private static long revision;
    private long version;
    public long version() { return version; }
    private static final class Scratch {
        final ByteBuffer words=ByteBuffer.allocateDirect(2<<20).order(ByteOrder.nativeOrder());
        final ByteBuffer check=Backend.AUDIT ? ByteBuffer.allocate(2<<20).order(ByteOrder.nativeOrder()) : null;
        final Quads.Encoder encoder=new Quads.Encoder();
        final CornerTable table=new CornerTable();
        final int[] bounds=COMPUTE ? new int[2] : null;
        ByteBuffer target;
        Quads staged;
    }
    private static final ThreadLocal<Scratch> LOCAL=ThreadLocal.withInitial(Scratch::new);
    private final Int2LongOpenHashMap ranges=new Int2LongOpenHashMap();
    private final Int2LongOpenHashMap bounds=COMPUTE ? new Int2LongOpenHashMap() : null;
    private final TreeMap<Integer,Audit> oracles=Backend.AUDIT ? new TreeMap<>() : null;
    private record Audit(Quads packet,byte[] gpu) {}
    private static long cubes,mixed,literals,merged,kept,source,restored,raw;
    public static String stats() {
        return " packets="+cubes+"/"+mixed+"/"+literals+" compressed="+kept+"/"+source+
                " raw="+raw+" merged="+merged+" restored="+restored;
    }

    static boolean stage(MeshLane lane,ByteBuffer target) {
        if (lane.size()==0 || target.position()!=0 || lane.size()>target.capacity()) return false;
        var s=LOCAL.get();
        s.target=null;
        s.staged=Quads.fromLane(lane,s.words);
        if (s.staged==null) return false;
        s.target=target;
        if (Backend.AUDIT) lane.write(target);
        else target.position(lane.size());
        return true;
    }

    public static int aligned(int offset) { return (offset+15)&-16; }

    /** High word is the vertex count. The low word becomes firstInstance. */
    public long command(int firstVertex) { return ranges.get(firstVertex); }
    public long bounds(int firstVertex) { return bounds.get(firstVertex); }

    public void remove(int offset) {
        version=++revision;
        ranges.remove(offset/28);
        if (COMPUTE) bounds.remove(offset/28);
        if (oracles!=null) oracles.remove(offset);
    }

    public ByteBuffer encode(int offset,ByteBuffer data) {
        int length=data.remaining(),first=offset/28;
        var s=LOCAL.get();
        var packet=data==s.target ? s.staged : null;
        version=++revision;
        if (COMPUTE) {
            s.bounds[0]=s.bounds[1]=0;
            bounds.remove(first);
        }
        s.target=null;
        s.staged=null;
        ranges.remove(first);
        if (oracles!=null) oracles.subMap(offset,true,offset+length,false).clear();
        source+=length;
        if (packet==null) packet=s.table.factor(data,s.words,s.bounds);
        if (packet==null) packet=Quads.freeForm(data);
        int aligned=aligned(offset);
        if (packet==null || offset%28!=0 || (aligned>>>4)>=0xffffff) {
            if (packet!=null && packet.cubes) { packet.restore(data);data.flip(); }
            raw+=length;
            return null;
        }
        int count=packet.count;
        int address=(aligned>>>4)+1;
        if (packet.cubes) {
            if (Backend.GREEDY) count=s.encoder.encodeGreedyCubes(packet,s.words);
            else s.encoder.encodeCompactCubes(packet,s.words,s.bounds);
            while ((s.words.position()&15)!=0) s.words.put((byte)0);
        } else if (packet.table) {
            address|=0x40000000;
        } else {
            Quads.Encoder.encodeFreeForm(packet,s.words);
            address|=0x80000000;
        }
        int size=s.words.position();
        if (size+aligned-offset>length) {
            if (packet.cubes && !Backend.AUDIT) { packet.restore(data);data.flip(); }
            raw+=length;
            return null;
        }
        if (oracles!=null) {
            packet.restore(s.check);
            if (s.check.flip().mismatch(data)!=-1) throw new AssertionError("Vulkan terrain packet");
            byte[] gpu=new byte[size];
            s.words.get(0,gpu);
            oracles.put(offset,new Audit(packet,gpu));
        }
        if (packet.cubes) cubes++;
        else if (packet.table) mixed++;
        else literals++;
        kept+=size;
        merged+=packet.count-count;
        if (COMPUTE && s.bounds[1]!=0) bounds.put(first,((long)s.bounds[1]<<32)|Integer.toUnsignedLong(s.bounds[0]));
        ranges.put(first,((long)count*6<<32)|Integer.toUnsignedLong(address));
        return s.words.flip();
    }

    // Only the fixture reads the original terrain bytes. Validate the entire
    // device payload before restoring even a single 64 KiB slice of the oracle.
    public record Read(int offset,byte[] expected,ByteBuffer result) {}
    public Read probe(int offset,int length) {
        if (oracles==null) throw new IllegalStateException("terrain readback requires audit");
        var e=oracles.floorEntry(offset);
        if (e==null) return null;
        int from=offset-e.getKey();
        Audit a=e.getValue();
        if (from>=a.packet.count*168) return null;
        var check=LOCAL.get().check;
        a.packet.restore(check);
        restored+=length;
        return new Read(aligned(e.getKey()),a.gpu,check.flip().slice(from,length));
    }
}
