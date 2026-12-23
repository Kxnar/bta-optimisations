package dev.kxnar.bta.mesh;

import java.nio.*;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.pos.TilePos;

/**
 * Builds one section into upload-ready packets. A worker reads the live block and
 * light arrays without a lock. Every change to them marks the section dirty again
 * afterwards, so a build that raced with an edit is always followed by another.
 */
final class SectionMesher {
    final MixedEmitter emitter=new MixedEmitter();
    private final TessellatorTerrainImpl out=new TessellatorTerrainImpl(1<<18);
    private final MeshLane lane=new MeshLane();
    private final TilePos min=new TilePos(),max=new TilePos();
    private final PacketEncoder encoder=Backend.DIRECT?new PacketEncoder():null;

    SectionMesh build(Scratch scratch,World world,Chunk[] near,int x,int y,int z,boolean worker) {
        boolean draws=emitter.load(near,x,y,z);
        if (emitter.foreign && worker) return SectionMesh.RETRY;
        long openings=emitter.openings();
        if (!draws) return SectionMesh.empty(emitter.tiles(),openings);
        Section whole=emitter.section();
        if (whole!=null) {
            lane.whole(whole);
            return lane.size()==0?SectionMesh.empty(null,openings):new SectionMesh(cubes(x,y,z),null,null,openings);
        }
        scratch.near=near;
        scratch.cx=x>>4;
        scratch.cz=z>>4;
        try {
            var cache=new ChunkCache(world,min.set(x-1,y-1,z-1),max.set(x+17,y+17,z+17),false);
            emitter.bind(cache);
            return new SectionMesh((emitter.passes&1)!=0?pass(0,x,y,z):null,(emitter.passes&2)!=0?pass(1,x,y,z):null,
                    emitter.tiles(),openings);
        } finally {
            emitter.bind(null);
            scratch.near=null;
        }
    }

    private Packet cubes(int x,int y,int z) {
        int size=lane.size();
        if (encoder!=null) {
            // The shared templates only pay off when enough quads use them.
            Packet packet=size/168>8*lane.section().shapes().length?encoder.cubes(lane):null;
            if (packet!=null) {
                if (Backend.AUDIT) audit(packet,expand(size));
                return packet;
            }
            return finish(expand(size),0,x,y,z);
        }
        byte[] data=new byte[size];
        lane.write(ByteBuffer.wrap(data).order(ByteOrder.nativeOrder()));
        return new Packet(data,size,size/168,0,null,null,true,false);
    }

    private ByteBuffer expand(int size) {
        out.data.resizeIfNeeded(size);
        ByteBuffer vertices=out.data.getBuffer().clear();
        lane.write(vertices);
        return vertices.flip();
    }

    private Packet pass(int pass,int x,int y,int z) {
        out.drawing=false;
        out.startDrawingQuads();
        // Coordinates are relative to a 512-block region, as in ChunkRendererMultiDraw.
        out.setTranslation(-((x>>9)<<9),0,-((z>>9)<<9));
        emitter.render(pass,out);
        out.setTranslation(0,0,0);
        out.drawing=false;
        ByteBuffer vertices=out.data.getBuffer().flip();
        return vertices.hasRemaining()?finish(vertices,pass,x,y,z):null;
    }

    private Packet finish(ByteBuffer vertices,int pass,int x,int y,int z) {
        int size=vertices.remaining();
        if (encoder!=null) {
            Packet packet=encoder.vertices(vertices,x&511,y,z&511,pass==0);
            if (Backend.AUDIT) audit(packet,vertices);
            return packet;
        }
        byte[] data=new byte[size];
        vertices.get(0,data);
        return new Packet(data,size,size/168,0,null,null,true,false);
    }

    /** The packet has to hold exactly BTA's quads, each of them once. */
    private static void audit(Packet packet,ByteBuffer vertices) {
        var made=ByteBuffer.allocate(packet.quads*168).order(ByteOrder.nativeOrder());
        PacketEncoder.restore(packet,made);
        var used=new java.util.BitSet();
        int from=0;
        for (int run=0;run<(packet.starts==null?1:PacketEncoder.RUNS);run++) {
            int end=packet.starts==null?packet.quads:packet.starts[run+1];
            for (int q=packet.starts==null?0:packet.starts[run];q<end;q++) {
                // Quads in one plane keep their order, so the first of the same is always the right one.
                int scan=packet.starts==null?q:0;
                while (scan<packet.quads && (used.get(scan) || !vertices.slice(scan*168,168).equals(made.slice(q*168,168)))) scan++;
                if (scan==packet.quads || packet.starts==null && scan!=q) throw new AssertionError("terrain packet differs in run "+run);
                used.set(scan);
                from++;
            }
        }
        if (from!=packet.quads || vertices.remaining()!=packet.quads*168) throw new AssertionError("terrain packet size");
    }
}
