package btaoptimisations.threads;

import org.lwjgl.system.JNI;
import org.lwjgl.system.linux.DynamicLinkLoader;

/**
 * Lowers the priority of a thread. Java's own thread priorities do nothing on Linux, so there we set the "nice" value of
 * the thread. Any thread may raise its own: https://man7.org/linux/man-pages/man2/setpriority.2.html
 */
public final class ThreadPriority {
    private static final int NICE_VALUE = Math.max(0, Math.min(19, Integer.getInteger("btaopt.nice", 10)));
    /** The address of the C function, or 0 if it is not available or not wanted. */
    private static final long SETPRIORITY = findSetPriority();
    /** Constants of setpriority. */
    private static final int PRIO_PROCESS = 0, CALLING_THREAD = 0;

    private ThreadPriority() {}

    private static long findSetPriority() {
        if (NICE_VALUE == 0 || !System.getProperty("os.name", "").startsWith("Linux")) return 0;
        try {
            long libc = DynamicLinkLoader.dlopen("libc.so.6", DynamicLinkLoader.RTLD_LAZY);
            return libc == 0 ? 0 : DynamicLinkLoader.dlsym(libc, "setpriority");
        } catch (Throwable unavailable) {
            return 0;
        }
    }

    /** Makes the calling thread give way to the game thread, the compiler and the graphics driver. */
    public static void background() {
        if (SETPRIORITY != 0) JNI.invokeI(PRIO_PROCESS, CALLING_THREAD, NICE_VALUE, SETPRIORITY);
    }
}
