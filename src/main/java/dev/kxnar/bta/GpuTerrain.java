package dev.kxnar.bta;

import java.nio.*;
import java.util.Arrays;
import java.util.concurrent.locks.ReentrantLock;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL43.*;

/**
 * Optional, independent compute context. Only the existing base worker borrows it.
 * The CPU solves the same job while the dispatch runs. No unverified result can
 * leave this method, including after a driver failure or an unsupported RNG draw.
 */
public final class GpuTerrain {
    static final boolean ENABLED=Boolean.getBoolean("btaopt.gpuTerrain");
    private static final boolean AUDIT=Boolean.getBoolean("btaopt.audit");
    private static final ReentrantLock lease=new ReentrantLock();
    private static volatile long window;
    private static GpuTerrain state;
    private static volatile boolean disabled;
    private GLCapabilities caps;
    private int program,input,output;
    private long calls,passed,rejected,uploaded,downloaded,elapsed;
    private final ByteBuffer params=BufferUtils.createByteBuffer(32+25*33*8);
    private final ByteBuffer data=BufferUtils.createByteBuffer(65536*(AUDIT ? 12 : 4));
    private final long[] values=AUDIT ? new long[65536] : null;
    private final int[] rolls=AUDIT ? new int[65536] : null;

    private static boolean supported(GLCapabilities gl) {
        return gl.OpenGL43 && gl.GL_ARB_gpu_shader_int64 && ByteOrder.nativeOrder()==ByteOrder.LITTLE_ENDIAN;
    }

    public static void open() {
        if (window!=0 || !supported(GL.getCapabilities()) || !System.getProperty("os.name").equals("Linux")) return;
        try {
            long handle=glfwCreateWindow(1,1,"BTA terrain compute",0,0);
            if (handle==0) return;
            disabled=false;
            state=new GpuTerrain();
            window=handle;
        } catch (RuntimeException unavailable) { disabled=true; }
    }

    public static void close() {
        lease.lock();
        try {
            long handle=window;
            window=0;
            // The context shares no objects. Destroying it releases the program
            // and both buffers, including partially initialized error paths.
            if (handle!=0) glfwDestroyWindow(handle);
            var s=state;
            state=null;
            System.out.println("GPUTERRAIN calls="+(s==null ? 0 : s.calls)+" matched="+(s==null ? 0 : s.passed)
                    +" rejected="+(s==null ? 0 : s.rejected)+" bytes="+(s==null ? 0 : s.uploaded)+"/"+(s==null ? 0 : s.downloaded)
                    +" ns="+(s==null ? 0 : s.elapsed)+" released="+(handle!=0));
        } finally { lease.unlock(); }
    }

    static BaseTerrain.Layers compute(BaseTerrain.Layout layout,double[] density) {
        if (window==0 || disabled || layout.bottom()!=0 || (layout.height()!=128 && layout.height()!=256)
                || density.length!=25*(layout.height()/8+1) || glfwGetCurrentContext()!=0 || !lease.tryLock())
            return new BaseTerrain.Layers(layout,density);
        try {
            if (window!=0 && !disabled) {
                long start=System.nanoTime();
                try {
                    glfwMakeContextCurrent(window);
                    if (glfwGetCurrentContext()!=window) throw new IllegalStateException("compute context unavailable");
                    if (state.caps==null) state.init();
                    else GL.setCapabilities(state.caps);
                    return state.generate(layout,density);
                } catch (RuntimeException failed) {
                    disabled=true;
                    System.err.println("[BTA Optimisations] GPU terrain disabled: "+failed.getMessage());
                } finally {
                    GL.setCapabilities(null);
                    glfwMakeContextCurrent(0);
                    state.elapsed+=System.nanoTime()-start;
                }
            }
        } finally { lease.unlock(); }
        return new BaseTerrain.Layers(layout,density);
    }

    private void init() {
        caps=GL.createCapabilities(true);
        if (!supported(caps)) throw new IllegalStateException("missing FP64/int64 compute support");
        int shader=glCreateShader(GL_COMPUTE_SHADER);
        if (shader==0) throw new IllegalStateException("no shader");
        try {
            String source=TerrainShader.SOURCE;
            if (AUDIT) source=source.replace("#version 430 core","#version 430 core\n#define CHECK_VALUES");
            glShaderSource(shader,source);
            glCompileShader(shader);
            if (glGetShaderi(shader,GL_COMPILE_STATUS)==0) throw new IllegalStateException(glGetShaderInfoLog(shader));
            program=glCreateProgram();
            glAttachShader(program,shader);
            glLinkProgram(program);
            if (glGetProgrami(program,GL_LINK_STATUS)==0) throw new IllegalStateException(glGetProgramInfoLog(program));
        } finally { glDeleteShader(shader); }
        glUseProgram(program);
        input=glGenBuffers();
        output=glGenBuffers();
        glBindBuffer(GL_SHADER_STORAGE_BUFFER,output);
        glBufferData(GL_SHADER_STORAGE_BUFFER,data.capacity(),GL_STREAM_READ);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,1,output);
        if (glGetError()!=GL_NO_ERROR) throw new IllegalStateException("compute storage unavailable");
    }

    private BaseTerrain.Layers generate(BaseTerrain.Layout l,double[] density) {
        long seed=l.x()*341873128712L+l.z()*132897987541L;
        params.clear().putLong((seed^0x5deece66dL)&0xffffffffffffL).putInt(l.height()).putInt(l.ocean());
        params.putInt(l.floor()).putInt(l.rock()).putInt(l.water()).putInt(0);
        for (double v:density) params.putDouble(v);
        glBindBuffer(GL_SHADER_STORAGE_BUFFER,input);
        glBufferData(GL_SHADER_STORAGE_BUFFER,params.flip(),GL_STREAM_DRAW);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,0,input);
        int cells=l.height()*256;
        glDispatchCompute(cells/64,1,1);
        glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
        glFlush();
        calls++;
        uploaded+=params.remaining();
        var cpu=new BaseTerrain.Layers(l,density,values,rolls);
        glBindBuffer(GL_SHADER_STORAGE_BUFFER,output);
        glGetBufferSubData(GL_SHADER_STORAGE_BUFFER,0,data.clear().limit(cells*(AUDIT ? 12 : 4)));
        if (glGetError()!=GL_NO_ERROR) throw new IllegalStateException("base terrain transfer failed");
        downloaded+=data.remaining();
        if (AUDIT && Boolean.getBoolean("btaopt.injectTerrainMismatch")) data.putInt(0,data.getInt(0)^1);
        var gpu=new BaseTerrain.Layers(density);
        for (int cell=0;cell<cells;cell++) {
            int word=data.getInt(cell*4);
            if (word==-1) { rejected++; return cpu; }
            if (AUDIT && (word>>>16!=rolls[cell] || data.getLong(cells*4+cell*8)!=values[cell]))
                return mismatch(cpu,cell);
            int id=word&65535, section=cell>>12;
            if (id!=0) {
                if (gpu.blocks[section]==null) gpu.blocks[section]=new short[4096];
                gpu.blocks[section][cell&4095]=(short)id;
                gpu.counts[section]++;
            }
        }
        if (!Arrays.equals(cpu.counts,gpu.counts) || !Arrays.deepEquals(cpu.blocks,gpu.blocks))
            return mismatch(cpu,-1);
        passed++;
        return gpu;
    }

    private BaseTerrain.Layers mismatch(BaseTerrain.Layers cpu,int cell) {
        disabled=true;
        rejected++;
        System.err.println("[BTA Optimisations] GPU terrain mismatch at cell "+cell+", using CPU");
        return cpu;
    }
}
