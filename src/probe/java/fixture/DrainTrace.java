package fixture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.StringJoiner;

/** Attribution only. Never included in production or ordinary timing runs. */
public final class DrainTrace {
    public static final boolean enabled = Boolean.getBoolean("fixture.trace");
    private static int first, stable;
    private static boolean previousClear;
    private static String reason;
    private static final ArrayList<String> rows = new ArrayList<>();

    private DrainTrace() {}

    public static void mark() {
        if (!enabled || !previousClear || reason != null) return;
        StringJoiner sources = new StringJoiner("/");
        int count = 0;
        for (var frame : new Throwable().getStackTrace()) {
            String name = frame.getClassName();
            if (!name.startsWith("net.minecraft.") || name.endsWith(".RenderGlobal")) continue;
            sources.add(name.substring(name.lastIndexOf('.') + 1) + "." + frame.getMethodName());
            if (++count == 9) break;
        }
        reason = sources.toString();
    }

    static boolean sample(int frame, int tick, int dirty, int light, int requests, int quiet) {
        if (first == 0 && quiet > 0) first = frame;
        if (stable == 0 && quiet == 180) stable = frame;
        if (first == 0) return false;
        if (previousClear && quiet == 0)
            rows.add(frame + "," + tick + "," + dirty + "," + light + "," + requests + ","
                    + (reason == null ? "other" : reason));
        reason = null;
        previousClear = quiet != 0;
        return frame - first < 4096;
    }

    static void finish() throws IOException {
        Files.write(Path.of("interruptions.csv"), rows);
        System.out.println("TRACE first=" + first + " stable=" + stable + " interruptions=" + rows.size());
    }
}
