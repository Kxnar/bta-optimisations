package dev.kxnar.bta.mesh;

import java.nio.ByteOrder;
import org.lwjgl.opengl.GL;
import static org.lwjgl.opengl.GL45.*;

public final class Backend {
    private Backend() {}
    public static final String REQUEST=System.getProperty("btaopt.renderer","stock");
    public static final boolean INTEROP=REQUEST.equals("interop");
    public static final boolean ENABLED=INTEROP || REQUEST.equals("gl") || REQUEST.equals("zink");
    public static final boolean DIRECT=REQUEST.equals("vulkan") || REQUEST.equals("direct");
    public static final boolean FAST_SCENE=ENABLED || DIRECT;
    public static boolean activeScene() { return DIRECT || ResidentTerrain.running(); }
    public static final boolean AUDIT=Boolean.getBoolean("btaopt.audit");
    public static final boolean GREEDY=Boolean.getBoolean("btaopt.greedy");
    public static final boolean HIZ=Boolean.getBoolean("btaopt.hiz");

    public static boolean supported() {
        var caps=GL.getCapabilities();
        String driver=glGetString(GL_RENDERER);
        return ENABLED && caps.OpenGL45 && caps.GL_ARB_shader_draw_parameters
                && ByteOrder.nativeOrder()==ByteOrder.LITTLE_ENDIAN
                && glGetInteger(GL_MAX_VERTEX_SHADER_STORAGE_BLOCKS)>=1
                && glGetInteger(GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS)>=8
                && glGetInteger64(GL_MAX_SHADER_STORAGE_BLOCK_SIZE)>=64L<<20
                && (!INTEROP || LiveTerrain.available())
                && (!REQUEST.equals("zink") || driver!=null && driver.contains("zink Vulkan")
                    && !driver.contains("llvmpipe") && !driver.contains("lavapipe"));
    }
}
