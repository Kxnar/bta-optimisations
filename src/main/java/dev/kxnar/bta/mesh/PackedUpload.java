package dev.kxnar.bta.mesh;

import java.nio.*;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;
import static org.lwjgl.opengl.GL43.*;

/** Optional transfer of final CPU mesh records to a temporary SSBO. No world or model queries. */
public final class PackedUpload {
    public static final boolean ENABLED=Boolean.getBoolean("btaopt.gpuUpload");
    private static final boolean AUDIT=Boolean.getBoolean("btaopt.audit");
    private static final boolean TRACE=Boolean.getBoolean("btaopt.traceUpload");
    private static final int STORAGE=GL_SHADER_STORAGE_BUFFER, BINDING=GL_SHADER_STORAGE_BUFFER_BINDING;
    private static final int LIMIT=2097152;
    private static final ThreadLocal<PackedUpload> LOCAL=ThreadLocal.withInitial(PackedUpload::new);

    private static final boolean PACE=Boolean.getBoolean("btaopt.paceUploads");
    private long fence,busy;
    private int depth,program,commands,alignment;
    private boolean attempted,failed;
    private ByteBuffer packet,readback;
    private ByteBuffer target;
    private MeshLane pending;
    private long submitted,compressed,expanded,checked;

    private PackedUpload() {}

    public static void enter() { LOCAL.get().depth++; }

    public static void leave() {
        var state=LOCAL.get();
        if (--state.depth==0) {
            state.pending=null;
            state.target=null;
        }
    }

    private boolean initialise() {
        if (attempted) return program!=0 && !failed;
        attempted=true;
        if (!GL.getCapabilities().OpenGL43 || ByteOrder.nativeOrder()!=ByteOrder.LITTLE_ENDIAN) return false;
        alignment=glGetInteger(GL_SHADER_STORAGE_BUFFER_OFFSET_ALIGNMENT);
        if (alignment<=0 || alignment%4!=0 || glGetInteger(GL_MAX_SHADER_STORAGE_BLOCK_SIZE)<LIMIT+alignment) return false;
        int shader=glCreateShader(GL_COMPUTE_SHADER);
        if (shader==0) return false;
        int candidate=0;
        try {
            glShaderSource(shader,ExpandShader.SOURCE);
            glCompileShader(shader);
            if (glGetShaderi(shader,GL_COMPILE_STATUS)==0) {
                if (AUDIT) throw new AssertionError(glGetShaderInfoLog(shader));
                return false;
            }
            candidate=glCreateProgram();
            if (candidate==0) return false;
            glAttachShader(candidate,shader);
            glLinkProgram(candidate);
            if (glGetProgrami(candidate,GL_LINK_STATUS)==0) {
                if (AUDIT) throw new AssertionError(glGetProgramInfoLog(candidate));
                return false;
            }
            commands=glGenBuffers();
            if (commands==0) return false;
            packet=BufferUtils.createByteBuffer(512*1024);
            readback=BufferUtils.createByteBuffer(LIMIT);
            program=candidate;
            return true;
        } finally {
            glDeleteShader(shader);
            if (program==0 && candidate!=0) glDeleteProgram(candidate);
        }
    }

    public static boolean stage(MeshLane lane,ByteBuffer dst) {
        var state=LOCAL.get();
        int bytes=lane.size();
        if (state.depth!=1 || state.pending!=null || bytes<32768 || bytes>LIMIT
                || dst.position()!=0 || dst.remaining()<bytes || !state.initialise()) return false;
        // Never defer publication. If our last dispatch is still in flight, use
        // the ordinary CPU expansion and GL upload at the same insertion point.
        if (PACE && state.fence!=0) {
            int status=glClientWaitSync(state.fence,0,0L);
            if (status==GL_TIMEOUT_EXPIRED) { state.busy++; return false; }
            glDeleteSync(state.fence);
            state.fence=0;
            if (status==GL_WAIT_FAILED) { state.failed=true; return false; }
        }
        if (!lane.transfer(state.packet.clear())) return false;
        state.packet.flip();
        state.target=dst;
        state.pending=lane;
        // BTA uses the position to choose or grow the destination range, then flips
        // this same private buffer immediately before its ordinary upload.
        dst.position(bytes);
        return true;
    }

    public static boolean issue(int buffer,int target,long position,ByteBuffer data) {
        var state=LOCAL.get();
        MeshLane lane=state.pending;
        if (lane==null || data!=state.target) return false;
        state.pending=null;
        state.target=null;
        if (state.dispatch(buffer,target,position,data,lane)) return true;
        // The ordinary glBufferSubData call consumes the original byte window.
        if (AUDIT) System.out.println("AUDIT GPU transfer CPU fallback");
        lane.write(data.duplicate());
        return false;
    }

    private boolean dispatch(int buffer,int binding,long pos,ByteBuffer data,MeshLane lane) {
        int bytes=lane.size();
        if (data.position()!=0 || data.remaining()!=bytes || pos<0 || pos%4!=0 || binding!=GL_ARRAY_BUFFER
                || buffer==0 || glGetInteger(GL_ARRAY_BUFFER_BINDING)!=buffer
                || glGetBufferParameteri64(GL_ARRAY_BUFFER,GL_BUFFER_SIZE)-pos<bytes
                || glGetInteger(BINDING)!=0 || glGetIntegeri(BINDING,0)!=0 || glGetIntegeri(BINDING,1)!=0) return false;
        int prefix=(int)(pos%alignment);
        packet.putInt(20,prefix/4);
        int oldProgram=glGetInteger(GL_CURRENT_PROGRAM);
        if (oldProgram!=0 && glGetProgrami(oldProgram,GL_DELETE_STATUS)!=0) return false;
        try {
            glBindBuffer(STORAGE,commands);
            glBufferData(STORAGE,packet,GL_STREAM_DRAW);
            if (glGetBufferParameteri(STORAGE,GL_BUFFER_SIZE)!=packet.remaining()) return false;
            glBindBufferBase(STORAGE,0,commands);
            glBindBufferRange(STORAGE,1,buffer,pos-prefix,bytes+prefix);
            glUseProgram(program);
            glDispatchCompute((packet.getInt(12)+63)/64,1,1);
            glMemoryBarrier(GL_VERTEX_ATTRIB_ARRAY_BARRIER_BIT | GL_BUFFER_UPDATE_BARRIER_BIT | GL_SHADER_STORAGE_BARRIER_BIT);
        } finally {
            glUseProgram(oldProgram);
            glBindBufferBase(STORAGE,0,0);
            glBindBufferBase(STORAGE,1,0);
            glBindBuffer(STORAGE,0);
        }
        if (AUDIT || submitted<3) {
            glGetBufferSubData(GL_ARRAY_BUFFER,pos,readback.clear().limit(bytes));
            lane.write(data.duplicate());
            int diff=data.mismatch(readback);
            if (diff!=-1 || glGetInteger(GL_CURRENT_PROGRAM)!=oldProgram || glGetInteger(BINDING)!=0
                    || glGetIntegeri(BINDING,0)!=0 || glGetIntegeri(BINDING,1)!=0) {
                if (AUDIT) throw new AssertionError("packed upload at "+pos+" mismatch="+diff);
                failed=true;
                return false;
            }
            checked++;
        }
        if (PACE) fence=glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE,0);
        submitted++;
        compressed+=packet.remaining();
        expanded+=bytes;
        return true;
    }

    public static void release() {
        var state=LOCAL.get();
        if (state.fence!=0) glDeleteSync(state.fence);
        if (PACE && (TRACE || AUDIT)) System.out.println("GPUUPLOAD busy="+state.busy);
        if (state.commands!=0) glDeleteBuffers(state.commands);
        if (state.program!=0) glDeleteProgram(state.program);
        if (TRACE || AUDIT) System.out.println("GPUUPLOAD draws="+state.submitted+" bytes="+state.compressed+
                "/"+state.expanded+" checked="+state.checked+" released="+(state.program!=0));
        LOCAL.remove();
    }
}
