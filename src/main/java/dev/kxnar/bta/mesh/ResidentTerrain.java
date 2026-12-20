package dev.kxnar.bta.mesh;

import java.nio.*;
import java.util.*;
import net.minecraft.client.render.terrain.VertexBuffer;
import org.lwjgl.BufferUtils;
import static org.lwjgl.opengl.GL45.*;

/** Render-thread owner. Logical entry offsets and BTA's visible HashSet order remain
 * authoritative. Arena offsets are private and independent of stock VBO growth. */
public final class ResidentTerrain {
    private static final boolean NATIVE=System.getProperty("btaopt.vulkanReplay")!=null;
    static final int CAPACITY=64<<20;
    static final class Ranges {
        final TreeMap<Integer,Integer> free=new TreeMap<>();
        Ranges(int capacity) { free.put(0,capacity); }
        int allocate(int bytes) {
            for (var e:free.entrySet()) {
                int pos=e.getKey(),available=e.getValue();
                if (available<bytes) continue;
                free.remove(pos);
                if (available>bytes) free.put(pos+bytes,available-bytes);
                return pos;
            }
            return -1;
        }
        void release(int pos,int bytes) {
            var left=free.lowerEntry(pos);
            if (left!=null && left.getKey()+left.getValue()==pos) {
                pos=left.getKey();
                bytes+=free.remove(pos);
            }
            Integer right=free.remove(pos+bytes);
            free.put(pos,bytes+(right==null ? 0 : right));
        }
    }

    private record Slice(Quads packet,int offset,int bytes,int quads) {}
    private final Ranges allocator=new Ranges(CAPACITY);
    private final Map<Long,Slice> slices=new HashMap<>();
    private final Set<Batch> lists=Collections.newSetFromMap(new IdentityHashMap<>());
    private final CornerTable corners=new CornerTable();
    private final Quads.Encoder encoder=new Quads.Encoder();
    private final ByteBuffer buffer=BufferUtils.createByteBuffer(2097152);
    private final ByteBuffer check=Backend.AUDIT ? BufferUtils.createByteBuffer(2097152) : null;
    private final int program,compute,arena;
    private final DepthHierarchy hierarchy=Backend.HIZ ? new DepthHierarchy() : null;
    private final int direction;
    private VertexBuffer owner;
    private Quads staged;
    private ByteBuffer target;
    private long packed,other,bytes,original,merged,draws,builds,commands,restored;
    private long spilled,mirrored,live,peak,backup,peakBackup;
    private static ResidentTerrain active;

    private ResidentTerrain(int program,int compute,int arena) {
        this.program=program;
        this.direction=glGetUniformLocation(program,"discardBackfaces");
        this.compute=compute;
        this.arena=arena;
        // A byte divided by 255 and a byte multiplied by the rounded reciprocal
        // differ for 126 input values. Match the pinned normalized vertex fetch.
        allocator.allocate(512*4);
        for (int i=0;i<256;i++) buffer.putFloat(i/255f);
        for (int i=0;i<256;i++) buffer.putFloat(Math.max(-1f,(byte)i/127f));
        glNamedBufferSubData(arena,0,buffer.flip());
    }

    public static boolean running() { return active!=null; }

    public static void link(int program) {
        int compute=DrawShaders.program(new int[]{GL_COMPUTE_SHADER},DrawShaders.COMMANDS);
        if (compute==0) return;
        int id=storage(CAPACITY);
        if (id==0) { glDeleteProgram(compute); return; }
        active=new ResidentTerrain(program,compute,id);
        System.out.println("RESIDENT backend="+Backend.REQUEST+" driver="+glGetString(GL_RENDERER));
    }

    static int storage(int capacity) {
        int id=glCreateBuffers();
        if (id==0) return 0;
        glNamedBufferStorage(id,capacity,GL_DYNAMIC_STORAGE_BIT);
        if (glGetNamedBufferParameteri(id,GL_BUFFER_SIZE)==capacity) return id;
        glDeleteBuffers(id);
        return 0;
    }

    static boolean stage(MeshLane lane,ByteBuffer target) {
        var a=active;
        if (a==null || lane.size()==0 || target.position()!=0 || lane.size()>target.capacity()) return false;
        a.staged=Quads.fromLane(lane,a.buffer);
        if (a.staged==null) return false;
        a.target=target;
        if (Backend.AUDIT) lane.write(target);
        else target.position(lane.size());
        return true;
    }

    public static void upload(VertexBuffer owner,int binding,long position,ByteBuffer data,boolean terrain) {
        var a=active;
        if (a==null || !terrain || binding!=GL_ARRAY_BUFFER) {
            glBufferSubData(binding,position,data);
            return;
        }
        Quads packet=a.target==data ? a.staged : null;
        a.target=null;
        a.staged=null;
        if (packet==null) packet=a.corners.factor(data,a.buffer);
        if (packet==null) packet=Quads.freeForm(data);
        if (a.owner==null) a.owner=owner;
        if (packet!=null && a.owner==owner) {
            if (Backend.AUDIT) {
                packet.restore(a.check);
                if (a.check.flip().mismatch(data)!=-1) throw new AssertionError("quad round trip");
            }
            int count=a.encoder.encode(packet,a.buffer,true,!Backend.GREEDY);
            int size=a.buffer.position();
            int offset=a.allocator.allocate(size);
            if (offset>=0) {
                glNamedBufferSubData(a.arena,offset,a.buffer.flip());
                if (Backend.AUDIT) {
                    glGetNamedBufferSubData(a.arena,offset,a.check.clear().limit(size));
                    if (a.check.mismatch(a.buffer)!=-1) throw new AssertionError("resident upload");
                }
                if (a.slices.put(position,new Slice(packet,offset,size,Backend.GREEDY ? count : packet.count))!=null)
                    throw new IllegalStateException("Duplicate terrain allocation");
                a.live+=size;
                a.peak=Math.max(a.peak,a.live);
                a.backup+=packet.source.length;
                a.peakBackup=Math.max(a.peakBackup,a.backup);
                if (packet.cubes) a.packed++; else a.other++;
                a.bytes+=size;
                a.original+=data.remaining();
                a.merged+=packet.count-count;
                if (!Backend.AUDIT) return;
                a.mirrored+=data.remaining();
                glBufferSubData(binding,position,data);
                return;
            } else if (packet.cubes && !Backend.AUDIT) {
                packet.restore(data);
                data.flip();
            }
        } else if (packet!=null && packet.cubes && !Backend.AUDIT) {
            packet.restore(data);
            data.flip();
        }
        a.spilled+=data.remaining();
        glBufferSubData(binding,position,data);
    }

    public static void remove(VertexBuffer owner,long position) {
        var a=active;
        if (a==null || a.owner!=owner) return;
        Slice slice=a.slices.remove(position);
        if (slice!=null) {
            a.allocator.release(slice.offset,slice.bytes);
            a.live-=slice.bytes;
            a.backup-=slice.packet.source.length;
            if (a.slices.isEmpty()) a.owner=null;
        }
    }

    public static final class Batch {
        private int source,indirect,capacity;
        private boolean valid,complete;
        private ByteBuffer upload;

        public void invalidate() { valid=false; }

        public void empty() {
            if (active!=null && active.lists.remove(this)) delete();
        }

        private void delete() {
            if (source!=0) glDeleteBuffers(source);
            if (indirect!=0) glDeleteBuffers(indirect);
            source=indirect=capacity=0;
            upload=null;
            valid=false;
        }

        private void candidates(ResidentTerrain a,IntBuffer first,IntBuffer sizes,int n) {
            upload.clear();
            complete=true;
            for (int i=0;i<n;i++) {
                int start=first.get(first.position()+i),count=sizes.get(sizes.position()+i);
                Slice s=a.slices.get(28L*start);
                if (s==null) {
                    complete=false;
                    upload.putInt(start).putInt(count).putLong(0);
                } else {
                    int type=s.packet.cubes ? 0 : s.packet.table ? 0x40000000 : Integer.MIN_VALUE;
                    upload.putInt(0).putInt(s.quads*6).putInt((s.offset/4+1)|type)
                            .putInt(Backend.HIZ ? s.packet.bounds() : 0);
                }
            }
        }

        private boolean prepare(ResidentTerrain a,IntBuffer first,IntBuffer sizes) {
            int n=first.remaining();
            if (n>capacity) {
                delete();
                capacity=Math.max(64,Integer.highestOneBit(n-1)<<1);
                source=storage(capacity*16);
                indirect=storage(capacity*16);
                if (source==0 || indirect==0) { delete(); return false; }
                upload=BufferUtils.createByteBuffer(capacity*16);
            }
            a.lists.add(this);
            candidates(a,first,sizes,n);
            glNamedBufferSubData(source,0,upload.flip());
            a.commands+=upload.remaining();
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,5,source);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,6,indirect);
            glUseProgram(a.compute);
            glUniform1ui(0,n);
            glDispatchCompute((n+63)/64,1,1);
            glMemoryBarrier(GL_COMMAND_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);
            glUseProgram(a.program);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,5,0);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,6,0);
            if (Backend.AUDIT) {
                glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
                ByteBuffer result=a.check.clear().limit(n*16);
                glGetNamedBufferSubData(indirect,0,result);
                for (int p=0;p<n*16;p+=16)
                    if (result.getInt(p)!=upload.getInt(p+4) || result.getInt(p+4)!=1
                            || result.getInt(p+8)!=upload.getInt(p) || result.getInt(p+12)!=upload.getInt(p+8))
                        throw new AssertionError("indirect command "+p);
            }
            a.builds++;
            return valid=true;
        }

        public boolean draw(VertexBuffer vbo,int mode,IntBuffer first,IntBuffer sizes) {
            var a=active;
            if (a==null || vbo!=a.owner || a.slices.isEmpty()) return false;
            if (mode!=GL_TRIANGLES || first.remaining()!=sizes.remaining() || first.remaining()==0
                    || glGetInteger(GL_CURRENT_PROGRAM)!=a.program || glGetInteger(GL_DRAW_INDIRECT_BUFFER_BINDING)!=0
                    || glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING)!=0
                    || glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,7)!=0
                    || !valid && (glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,5)!=0
                               || glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,6)!=0 || !prepare(a,first,sizes))) {
                unlink();
                return false;
            }
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,7,a.arena);
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER,indirect);
            if (NATIVE) VulkanReplay.begin(a.program,a.arena,indirect,first.remaining(),complete);
            if (a.direction>=0) glUniform1i(a.direction,
                    glIsEnabled(GL_CULL_FACE) && glGetInteger(GL_FRONT_FACE)==GL_CCW
                    && glGetInteger(GL_CULL_FACE_MODE)==GL_BACK && glGetInteger(GL_CLIP_ORIGIN)==GL_LOWER_LEFT ? 1 : 0);
            if (a.hierarchy!=null && a.hierarchy.usable(first.remaining()))
                a.hierarchy.draw(first.remaining(),source,a.program);
            else glMultiDrawArraysIndirect(mode,0L,first.remaining(),0);
            if (a.direction>=0) glUniform1i(a.direction,0);
            if (NATIVE) VulkanReplay.compare();
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER,0);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,7,0);
            a.draws++;
            return true;
        }
    }

    public static void unlink() { release(true); }
    public static void shutdown() { release(false); }
    private static void release(boolean restore) {
        var a=active;
        if (a==null) return;
        active=null;
        // A shader pack may unlink without rebuilding any section. Recreate every
        // logical VBO range before returning control to a different shader.
        if (restore) for (var e:a.slices.entrySet()) {
            e.getValue().packet.restore(a.buffer);
            glNamedBufferSubData(a.owner.getVbo(),e.getKey(),a.buffer.flip());
            a.restored+=a.buffer.remaining();
        }
        for (Batch list:a.lists) list.delete();
        if (a.hierarchy!=null) {
            System.out.println("HIZ passes="+a.hierarchy.passes+" audited_rejections="+a.hierarchy.rejected);
            a.hierarchy.close();
        }
        glDeleteBuffers(a.arena);
        glDeleteProgram(a.compute);
        System.out.println("RESIDENT draws="+a.draws+" dispatches="+a.builds+" cubes="+a.packed+" other="+a.other
                +" merged="+a.merged+" bytes="+a.bytes+"/"+a.original+" commands="+a.commands+" restored="+a.restored
                +MeshBatch.owner().stats()+" spill="+a.spilled+" mirror="+a.mirrored+" peak_gpu="+a.peak
                +" peak_backup="+a.peakBackup);
    }
}
