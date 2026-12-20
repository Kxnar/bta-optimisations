package dev.kxnar.bta;

import java.nio.IntBuffer;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;
import static org.lwjgl.opengl.GL41.*;

/** Ordered draw commands for an unchanged terrain list. No shader, index or vertex changes. */
public final class IndirectCommands {
    private static final int MAX=8192;
    private static final boolean AUDIT=Boolean.getBoolean("btaopt.audit");
    private static final boolean TRACE=Boolean.getBoolean("btaopt.traceIndirect");
    private static final ThreadLocal<Pool> POOL=new ThreadLocal<>();
    private Slot slot;
    private int stable;

    private static final class Slot {
        int name, count;
        IndirectCommands owner;
    }

    private static final class Pool {
        final GLCapabilities context=GL.getCapabilities();
        final Slot[] slots=new Slot[24];
        final IntBuffer commands=BufferUtils.createIntBuffer(MAX*4);
        int next;
        long draws,uploads;
        boolean failed;

        Slot allocate(IndirectCommands owner) {
            int index=next;
            next=(next+1)%slots.length;
            Slot s=slots[index];
            if (s==null) slots[index]=s=new Slot();
            if (s.owner!=null) s.owner.slot=null;
            s.owner=owner;
            s.count=0;
            return s;
        }
    }

    public static void release() {
        Pool pool=POOL.get();
        if (pool==null) return;
        POOL.remove();
        int freed=0;
        for (Slot s : pool.slots) if (s!=null) {
            if (s.owner!=null) s.owner.slot=null;
            if (s.name!=0 && GL.getCapabilities()==pool.context) {
                glDeleteBuffers(s.name);
                if (AUDIT && glIsBuffer(s.name)) throw new AssertionError("retained terrain commands");
                freed++;
            }
        }
        if (TRACE || AUDIT) System.out.println("INDIRECT draws="+pool.draws+" uploads="+pool.uploads+" freed="+freed);
    }

    public void invalidate() {
        stable=0;
        if (slot!=null) slot.count=0;
    }

    static boolean pack(IntBuffer target,IntBuffer first,IntBuffer count) {
        if (first.remaining()!=count.remaining() || first.remaining()>target.capacity()/4) return false;
        target.clear();
        for (int i=0;i<first.remaining();i++) {
            int pos=first.get(first.position()+i), n=count.get(count.position()+i);
            if (n<0 || pos<0) return false;
            target.put(n).put(1).put(pos).put(0);
        }
        target.flip();
        return true;
    }

    private static boolean matches(IntBuffer words,IntBuffer first,IntBuffer count) {
        for (int i=0;i<first.remaining();i++) {
            if (words.get(i*4)!=count.get(count.position()+i) || words.get(i*4+1)!=1
                    || words.get(i*4+2)!=first.get(first.position()+i) || words.get(i*4+3)!=0) return false;
        }
        return true;
    }

    public boolean draw(int mode,IntBuffer first,IntBuffer count) {
        int n=first.remaining();
        if (n<4 || n>MAX || count.remaining()!=n || mode!=GL_TRIANGLES) return false;
        if (stable<2) { stable++; return false; }
        var caps=GL.getCapabilities();
        if (!(caps.OpenGL43 || caps.GL_ARB_multi_draw_indirect) || caps.glMultiDrawArraysIndirect==0) return false;
        Pool pool=POOL.get();
        if (pool==null) POOL.set(pool=new Pool());
        if (pool.context!=caps || pool.failed) return false;
        if (slot==null) slot=pool.allocate(this);
        int previous=glGetInteger(GL_DRAW_INDIRECT_BUFFER_BINDING);
        if (previous!=0) return false;
        try {
            boolean upload=slot.count!=n;
            if (upload) {
                if (!pack(pool.commands,first,count)) return false;
                if (slot.name!=0) glDeleteBuffers(slot.name);
                slot.name=glGenBuffers();
                if (slot.name==0) { pool.failed=true; return false; }
                glBindBuffer(GL_DRAW_INDIRECT_BUFFER,slot.name);
                glBufferData(GL_DRAW_INDIRECT_BUFFER,pool.commands,GL_STATIC_DRAW);
                if (glGetBufferParameteri(GL_DRAW_INDIRECT_BUFFER,GL_BUFFER_SIZE)!=16*n) {
                    pool.failed=true;
                    return false;
                }
                slot.count=n;
                pool.uploads++;
            } else glBindBuffer(GL_DRAW_INDIRECT_BUFFER,slot.name);
            if (AUDIT && (upload || pool.draws<64 || (pool.draws&127)==0)) {
                pool.commands.clear().limit(n*4);
                glGetBufferSubData(GL_DRAW_INDIRECT_BUFFER,0L,pool.commands);
                if (!matches(pool.commands,first,count)) throw new AssertionError("indirect draw order");
            }
            GL43.glMultiDrawArraysIndirect(mode,0L,n,16);
            if (AUDIT) {
                int error=glGetError();
                if (error!=GL_NO_ERROR) throw new AssertionError("GL error during indirect audit "+error);
            }
            pool.draws++;
            return true;
        } finally {
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER,previous);
            if (AUDIT && glGetInteger(GL_DRAW_INDIRECT_BUFFER_BINDING)!=previous)
                throw new AssertionError("indirect state leak");
        }
    }
}
