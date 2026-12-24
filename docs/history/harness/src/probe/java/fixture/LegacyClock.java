package fixture;

import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import net.minecraft.client.Minecraft;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL41;

public final class LegacyClock {
    public static boolean active;
    public static long now;

    static void scene(Minecraft minecraft) throws Exception {
        var gui = Class.forName("useless.legacyui.gui.screens.UtilGui");
        var alpha = gui.getMethod("getHotbarAlpha");
        alpha.invoke(null); // Let LegacyUI process the current slot before reading its epoch.
        var epoch = gui.getDeclaredField("timeHotbarLastActive");
        epoch.setAccessible(true);
        long origin = epoch.getLong(null);
        var settings = Class.forName("useless.legacyui.settings.LegacySettings");
        var delay = settings.getField("HUD_FADEOUT_DELAY").get(null);
        long onset = Math.round((float) Scenario.field(delay, "value") * 10000f);
        int w = minecraft.gameWindow.getWidthPixels(), h = minecraft.gameWindow.getHeightPixels();
        var pixels = BufferUtils.createByteBuffer(w * h * 4);
        var trace = new Checks();
        var frames = new HashSet<String>();
        try {
            active = true;
            float previous = 2;
            for (long offset : new long[] {0, onset + 250, onset + 1100}) {
                now = origin + offset;
                float opacity = (float) alpha.invoke(null);
                if (!(opacity < previous) || (offset == 0 && opacity != 1f))
                    throw new AssertionError("fade phase " + opacity);
                trace.data.writeFloat(opacity);
                previous = opacity;
                Checks.settle(minecraft);
                GL41.glReadPixels(0, 0, w, h, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, pixels.clear());
                var hash = MessageDigest.getInstance("SHA-256");
                hash.update(pixels);
                byte[] digest = hash.digest();
                trace.data.write(digest);
                frames.add(HexFormat.of().formatHex(digest));
            }
            if (frames.size() != 3) throw new AssertionError("missing HUD fade");
            trace.report("legacyhud-3");
            now = origin;
            new Checks().scene(minecraft);
        } finally {
            active = false;
        }
    }
}
