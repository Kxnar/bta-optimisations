package fixture;

import org.lwjgl.opengl.GL41;

/** Fixed-size live windows, with a GPU completion boundary at each switch. */
public final class UploadTrial {
    public static final boolean ENABLED = Boolean.getBoolean("fixture.uploadTrial");
    public static final String ORDER = "ABABBAABBAAB";
    public static final int WINDOW = 768;
    public static boolean bypass;
    public static int calls;
    private static int dirty, ticks;
    private static long start;

    private UploadTrial() {}

    static void boundary(int elapsed, int tick, boolean drained) {
        if (elapsed > 0 && !drained) dirty++;
        if (elapsed % WINDOW != 0) return;
        int index = elapsed / WINDOW;
        if (index > ORDER.length()) return;
        GL41.glFinish();
        if (index != 0) {
            long time = System.nanoTime() - start;
            System.out.println("UPLOAD " + ORDER.charAt(index - 1) + " " + time + " " + calls + " " + dirty + " "
                    + (tick - ticks));
            if (calls == 0) throw new AssertionError("upload observer inactive");
        }
        bypass = index < ORDER.length() && ORDER.charAt(index) == 'A';
        ticks = tick;
        calls = dirty = 0;
        start = System.nanoTime();
    }
}
