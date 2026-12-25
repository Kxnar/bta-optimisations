package dev.kxnar.bta.threads;

import org.lwjgl.system.JNI;
import org.lwjgl.system.linux.DynamicLinkLoader;

/**
 * Java ignores thread priorities on Linux, so a full set of workers takes the
 * processor away from the game thread. Linux keeps a nice value for each
 * thread, and any thread may raise its own.
 */
public final class ThreadPriority {
    private static final int LEVEL = Math.max(0, Math.min(19, Integer.getInteger("btaopt.nice", 10)));
    private static final long SETPRIORITY = find();

    private ThreadPriority() {}

    private static long find() {
        if (LEVEL == 0 || !System.getProperty("os.name", "").startsWith("Linux")) return 0;
        try {
            long libc = DynamicLinkLoader.dlopen("libc.so.6", DynamicLinkLoader.RTLD_LAZY);
            return libc == 0 ? 0 : DynamicLinkLoader.dlsym(libc, "setpriority");
        } catch (Throwable unavailable) {
            return 0;
        }
    }

    /** Let the game thread, the compiler and the driver go before the calling thread. */
    public static void background() {
        // PRIO_PROCESS with id 0 is the calling thread on Linux.
        if (SETPRIORITY != 0) JNI.invokeI(0, 0, LEVEL, SETPRIORITY);
    }
}
