package dev.kxnar.bta.mesh;

import java.nio.ByteBuffer;
import org.lwjgl.BufferUtils;
import static org.lwjgl.opengl.GL45.*;

/** One *additional*, native Vulkan graphics pass. Never commit its framebuffer
 * until the offscreen comparison is exact. No GL pointers cross the JNI call. */
final class VulkanReplay {
    private static final String LIBRARY=System.getProperty("btaopt.vulkanReplay");
    private static String vertex,fragment;
    private static boolean attempted;
    private static ByteBuffer output;
    private static int width,height;
    private static long started;

    private static native boolean render(String vertex,String fragment,int program,int arena,
            int commands,int draws,int width,int height,ByteBuffer result);

    static void sources(String vs,String fs) {
        if (LIBRARY==null || attempted || Backend.GREEDY || Boolean.getBoolean("btaopt.directional")) return;
        vertex=VulkanShaders.translate(vs,true);
        fragment=VulkanShaders.translate(fs,false);
    }

    static void begin(int program,int arena,int commands,int n,boolean complete) {
        if (LIBRARY==null || attempted || vertex==null || !complete || n<2 || n>16384
                || !glIsEnabled(GL_DEPTH_TEST) || !glGetBoolean(GL_DEPTH_WRITEMASK)
                || glIsEnabled(GL_BLEND) || glIsEnabled(GL_STENCIL_TEST) || glIsEnabled(GL_SCISSOR_TEST)
                || glGetInteger(GL_SAMPLES)>1 || glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING)!=0
                || glGetInteger(GL_PACK_ROW_LENGTH)!=0 || glGetInteger(GL_PACK_SKIP_PIXELS)!=0
                || glGetInteger(GL_PACK_SKIP_ROWS)!=0 || glGetInteger(GL_PACK_ALIGNMENT)>4) return;
        int[] viewport=new int[4];
        glGetIntegerv(GL_VIEWPORT,viewport);
        width=viewport[2]; height=viewport[3];
        if (viewport[0]!=0 || viewport[1]!=0 || width<1 || height<1 || width>4096 || height>4096) return;
        attempted=true;
        started=System.nanoTime();
        int read=glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        try {
            System.load(LIBRARY);
            glBindFramebuffer(GL_READ_FRAMEBUFFER,glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING));
            glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
            ByteBuffer result=BufferUtils.createByteBuffer(width*height*8);
            if (render(vertex,fragment,program,arena,commands,n,width,height,result)) output=result;
        } catch (LinkageError | SecurityException error) {
            System.err.println("Vulkan replay unavailable: "+error.getClass().getSimpleName());
        } finally { glBindFramebuffer(GL_READ_FRAMEBUFFER,read); }
    }

    static void compare() {
        if (output==null) return;
        int read=glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        try {
            glBindFramebuffer(GL_READ_FRAMEBUFFER,glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING));
            int pixels=width*height;
            ByteBuffer reference=BufferUtils.createByteBuffer(pixels*4);
            glReadPixels(0,0,width,height,GL_RGBA,GL_UNSIGNED_BYTE,reference);
            int color=0,depth=0,one=0;
            long maximum=0;
            for (int i=0;i<pixels;i++) if (reference.getInt(4*i)!=output.getInt(4*i)) color++;
            boolean fixed=glGetFramebufferAttachmentParameteri(GL_DRAW_FRAMEBUFFER,
                    glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING)==0 ? GL_DEPTH : GL_DEPTH_ATTACHMENT,
                    GL_FRAMEBUFFER_ATTACHMENT_DEPTH_SIZE)==24;
            glReadPixels(0,0,width,height,GL_DEPTH_COMPONENT,fixed ? GL_UNSIGNED_INT : GL_FLOAT,reference);
            for (int i=0;i<pixels;i++) {
                int a=reference.getInt(4*i),b=output.getInt(4*(pixels+i));
                long delta=fixed ? Math.abs((a>>>8)-(b&0xffffff)) : Math.abs((long)a-b);
                if (delta!=0) depth++;
                if (delta==1) one++;
                maximum=Math.max(maximum,delta);
            }
            System.out.println("VULKAN_COMPARE pixels="+pixels+" different_rgba="+color+" different_depth="+depth
                    +" one_step="+one+" max_steps="+maximum+" elapsed_ns="+(System.nanoTime()-started));
        } finally {
            glBindFramebuffer(GL_READ_FRAMEBUFFER,read);
            output=null;
        }
    }
}
