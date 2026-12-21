package dev.kxnar.bta.mesh;

import org.lwjgl.opengl.GL;

/** Optional module. The regular client does not require the LWJGL Vulkan bindings. */
public abstract class LiveTerrain {
    private static LiveTerrain current;
    private static boolean disabled;
    private static String vertex,fragment;

    static boolean available() {
        var caps=GL.getCapabilities();
        if (disabled || !caps.GL_EXT_memory_object || !caps.GL_EXT_semaphore || !caps.GL_EXT_memory_object_fd || !caps.GL_EXT_semaphore_fd
                || Backend.HIZ || Backend.GREEDY || Boolean.getBoolean("btaopt.directional")
                || ResidentTerrain.NATIVE) return false;
        try {
            var loader=LiveTerrain.class.getClassLoader();
            for (String name:new String[]{"org.lwjgl.vulkan.VK13","org.lwjgl.util.shaderc.Shaderc",
                    "dev.kxnar.bta.mesh.VulkanTerrain"}) Class.forName(name,false,loader);
            return true;
        } catch (ReflectiveOperationException | LinkageError e) {
            fail(e);
            return false;
        }
    }

    static void sources(String vs,String fs) {
        vertex=VulkanShaders.translate(vs,true);
        fragment=VulkanShaders.translate(fs,false);
    }

    static void link(int program) {
        try {
            current=(LiveTerrain)Class.forName("dev.kxnar.bta.mesh.VulkanTerrain").getConstructor().newInstance();
            current.start(program,vertex,fragment);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) { fail(e); }
    }

    static void upload(int arena,int offset,int size) {
        if (current!=null) current.copy(arena,offset,size);
    }

    static final class Cull {
        final float[] planes=new float[24];
        int flags,source;
        float x,y,z;
    }

    static boolean active() { return current!=null; }
    static boolean draw(int indirect,int count,boolean indexed,boolean solid,Cull cull) {
        if (current==null) return false;
        try { return current.submit(indirect,count,indexed,solid,cull); }
        catch (LinkageError | RuntimeException e) { fail(e); return false; }
    }

    private static int scope;
    public static void begin() { scope++; }
    public static void end() {
        if (--scope==0) flush();
    }
    static boolean scoped() { return scope!=0; }
    static void flush() {
        if (current==null) return;
        try { current.finish(); }
        catch (LinkageError | RuntimeException e) { fail(e); }
    }
    abstract void finish();

    public static boolean present(long window) {
        if (current==null) return false;
        try { return current.swap(window); }
        catch (LinkageError | RuntimeException e) { fail(e); return false; }
    }

    private static void fail(Throwable e) {
        System.err.println("VK_FAILURE "+e);
        if (Backend.AUDIT) e.printStackTrace();
        disabled=true;
        close();
    }

    static void close() {
        var old=current;
        current=null;
        if (old!=null) old.dispose();
    }

    abstract void start(int program,String vs,String fs);
    abstract void copy(int arena,int offset,int size);
    abstract boolean submit(int indirect,int count,boolean indexed,boolean solid,Cull cull);
    abstract boolean swap(long window);
    abstract void dispose();
}
