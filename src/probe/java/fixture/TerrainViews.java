package fixture;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScreenPhotoMode;
import net.minecraft.client.input.InputDevice;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.font.FontRendererDefault;
import net.minecraft.client.render.font.Fonts;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.renderer.Shaders;
import net.minecraft.client.render.renderer.State;
import net.minecraft.client.render.shader.PhotoModeRenderer;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.entity.TileEntitySign;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.weather.Weathers;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL41;

/** Only disposable, drained worlds. The elevated pad spans the negative and positive
 * regions and supplies large coplanar quads surrounded by independently lit edges. */
final class TerrainViews {
    private static void save(ByteBuffer rgba, int w, int h, String name) throws IOException {
        var frame = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int p = (y * w + x) * 4;
                frame.setRGB(
                        x,
                        h - 1 - y,
                        (rgba.get(p + 3) & 255) << 24
                                | (rgba.get(p) & 255) << 16
                                | (rgba.get(p + 1) & 255) << 8
                                | (rgba.get(p + 2) & 255));
            }
        ImageIO.write(frame, "png", new File(name + ".png"));
    }

    static void run(Minecraft minecraft) throws Exception {
        var w = minecraft.currentWorld;
        var dirty = (List<?>) Scenario.field(minecraft.renderGlobal, "dirtyChunks");
        var pos = new TilePos();
        int width = minecraft.gameWindow.getWidthPixels(), height = minecraft.gameWindow.getHeightPixels();
        var pixels = BufferUtils.createByteBuffer(width * height * 4);
        var hash = MessageDigest.getInstance("SHA-256");
        var original = GameSettings.FOV.value;
        var deadline = System.nanoTime() + 45_000_000_000L;
        try {
            for (int x = -32; x < 32; x++)
                for (int z = -32; z < 32; z++) {
                    w.setBlockTypeNotify(pos.set(x, 113, z), Blocks.STONE);
                    if (x >= 0 && z >= 0) {
                        w.setBlockTypeNotify(pos.set(x, 65, z), Blocks.BASALT);
                        w.setBlockTypeNotify(pos.set(x, 49, z), Blocks.STONE);
                    }
                    if (z == 24 || z == -24 || x == 27 || x == -27)
                        for (int y = 114; y < 124; y++) w.setBlockTypeNotify(pos.set(x, y, z), Blocks.GRANITE);
                }
            for (int pass = 0; pass < 6; pass++) {
                if (pass == 2) {
                    for (int x = -2; x <= 2; x++)
                        for (int z = 13; z <= 18; z++) w.setBlockTypeNotify(pos.set(x, 113, z), Blocks.AIR);
                    w.setBlockTypeNotify(pos.set(0, 114, 14), Blocks.GLOWSTONE);
                }
                if (pass == 5) Shaders.reload();
                GameSettings.FOV.value = pass == 4 ? original * 0.75f : original;
                int yaw = pass == 5 ? 180 : pass == 1 ? 45 : 0;
                double x = pass == 1 ? 12.5 : 4.5, z = pass == 5 ? 12.5 : 4.5;
                int pitch = pass == 3 ? 78 : 22;
                minecraft.thePlayer.moveTo(x, 118, z, yaw, pitch);
                minecraft.thePlayer.yRotO = yaw;
                minecraft.thePlayer.xRotO = pitch;
                minecraft.renderGlobal.resortChunks((int) Math.floor(x), 118, (int) Math.floor(z));
                while (w.updatingLighting()) if (System.nanoTime() > deadline) throw new AssertionError("pad light");
                int attempts = 0;
                while (!dirty.isEmpty()) {
                    minecraft.renderGlobal.updateDirtyChunks(minecraft.activeCamera);
                    if (++attempts > 4096 || System.nanoTime() > deadline)
                        throw new AssertionError("pad build " + pass + " left=" + dirty.size());
                }
                for (int frame = 0; frame < 17; frame++) {
                    Checks.settle(minecraft);
                    GL41.glReadPixels(0, 0, width, height, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, pixels.clear());
                    hash.update(pixels);
                    if (frame == 0 || frame == 16) {
                        if (frame == 16) save(pixels, width, height, "pad-" + pass);
                        System.out.println("CHECK pad-" + pass + "-" + frame + " "
                                + HexFormat.of().formatHex(hash.digest()));
                    }
                }
                if (pass == 4) {
                    var renderer = minecraft.renderer;
                    var screen = new ScreenPhotoMode();
                    int tick = minecraft.thePlayer.tickCount;
                    System.out.println(
                            "FIXTURE photo input tick=" + tick + " body=" + minecraft.thePlayer.yBodyRot + " walk="
                                    + minecraft.thePlayer.walkAnimPos + " speed=" + minecraft.thePlayer.walkAnimSpeed);
                    try {
                        minecraft.displayScreen(screen);
                        if (!(minecraft.renderer instanceof PhotoModeRenderer photo))
                            throw new AssertionError("photo renderer");
                        int effects = Boolean.getBoolean("fixture.allEffects") ? PhotoModeRenderer.shaders.length : 2;
                        for (int effect = 0; effect < effects; effect++) {
                            if (effect != 0) photo.next();
                            // MobRenderer.getLimbPitch uses tickCount + partialTick.
                            // No simulation runs inside this render-only fixture.
                            minecraft.thePlayer.tickCount = 64 + effect * 23;
                            Checks.settle(minecraft);
                            GL41.glReadPixels(0, 0, width, height, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, pixels.clear());
                            hash.update(pixels);
                            save(pixels, width, height, "photo-" + effect);
                            System.out.println("CHECK photo-" + effect + " "
                                    + HexFormat.of().formatHex(hash.digest()));
                        }
                    } finally {
                        minecraft.thePlayer.tickCount = tick;
                        minecraft.displayScreen(null);
                    }
                    if (minecraft.renderer != renderer) throw new AssertionError("photo restore");
                }
            }
            if (Boolean.getBoolean("fixture.allEffects")) {
                // Freeze only the diagnostic renderer inputs. Precipitation's UVs
                // use WorldRenderer.tick, independent of the world clock.
                var timer = WorldRenderer.class.getDeclaredField("tick");
                timer.setAccessible(true);
                int saved = timer.getInt(minecraft.worldRenderer);
                // RenderGlobal integrates wind independently of precipitation.
                // Use identical non-zero displacement at both interpolation endpoints.
                String[] cloud = {"lastCloudOffsetX", "cloudOffsetX", "lastCloudOffsetZ", "cloudOffsetZ"};
                float[] sample = {53.25f, 54.5f, -15.5f, -16.75f}, prior = new float[4];
                var fields = new Field[4];
                for (int i = 0; i < 4; i++) {
                    fields[i] = minecraft.renderGlobal.getClass().getDeclaredField(cloud[i]);
                    fields[i].setAccessible(true);
                    prior[i] = fields[i].getFloat(minecraft.renderGlobal);
                }
                System.out.println(
                        "FIXTURE wind prior=" + Arrays.toString(prior) + " sample=" + Arrays.toString(sample));
                var wm = w.getWeatherManager();
                var current = wm.getCurrentWeather();
                var next = wm.getNextWeather();
                var previous = wm.getLastWeather();
                long duration = wm.getWeatherDuration();
                float strength = wm.getWeatherIntensity(), power = wm.getWeatherPower();
                var variants = List.of(
                        Weathers.OVERWORLD_CLEAR,
                        Weathers.OVERWORLD_RAIN,
                        Weathers.OVERWORLD_SNOW,
                        Weathers.OVERWORLD_FOG);
                try {
                    minecraft.thePlayer.moveTo(4.5, 118, 4.5, 0, -12);
                    minecraft.thePlayer.yRotO = 0;
                    minecraft.thePlayer.xRotO = -12;
                    timer.setInt(minecraft.worldRenderer, 137);
                    for (int i = 0; i < 4; i++) fields[i].setFloat(minecraft.renderGlobal, sample[i]);
                    for (int i = 0; i < variants.size(); i++) {
                        wm.overrideWeather(variants.get(i), next, 1200L, 1, 1);
                        Checks.settle(minecraft);
                        GL41.glReadPixels(0, 0, width, height, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, pixels.clear());
                        save(pixels, width, height, "weather-view-" + i);
                        hash.update(pixels);
                        System.out.println(
                                "CHECK weather-view-" + i + " " + HexFormat.of().formatHex(hash.digest()));
                    }
                    if (Boolean.getBoolean("fixture.hudTrial")) {
                        wm.overrideWeather(variants.get(0), next, 1200L, 1, 1);
                        hud(minecraft, width, height, pixels);
                    }
                } finally {
                    for (int i = 0; i < 4; i++) fields[i].setFloat(minecraft.renderGlobal, prior[i]);
                    timer.setInt(minecraft.worldRenderer, saved);
                    wm.overrideWeather(previous, next, duration, strength, power);
                    wm.overrideWeather(current, next, duration, strength, power);
                }
            }
        } finally {
            GameSettings.FOV.value = original;
        }
    }

    private static void hud(Minecraft minecraft, int width, int height, ByteBuffer pixels) throws Exception {
        var oldFont = GameSettings.FONT.value;
        var oldFps = GameSettings.FPS_IN_OVERLAY.value;
        var oldVignette = GameSettings.VIGNETTE.value;
        var oldDebug = minecraft.lingDebugFPS;
        var world = minecraft.currentWorld;
        var hash = MessageDigest.getInstance("SHA-256");
        try {
            GameSettings.FPS_IN_OVERLAY.value = true;
            GameSettings.VIGNETTE.value = false;
            minecraft.thePlayer.moveTo(4.5, 114, 4.5, 0, 0);
            minecraft.thePlayer.yRotO = minecraft.thePlayer.xRotO = 0;
            for (int i = 1; i <= 7; i++) DenseScene.sign(world, i, 114, 9, false);
            var sign = (TileEntitySign) world.getTileEntity(new TilePos(4, 114, 9));
            while (world.updatingLighting()) {}
            for (int i = 0; i < 24; i++) Checks.settle(minecraft);
            String original = null;
            for (int i = 0; i < 7; i++) {
                minecraft.lingDebugFPS = i == 2 ? "83 fps" : "431 fps";
                GameSettings.FONT.value = i == 3 ? Fonts.MONOSPACE : oldFont;
                sign.signText[0] = i == 4 ? "edited" : "Row 4/9";
                sign.lineBeingEdited = i == 5 ? 0 : -1;
                Checks.settle(minecraft);
                GL41.glReadPixels(0, 0, width, height, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, pixels.clear());
                save(pixels, width, height, "hud-live-" + i);
                hash.update(pixels);
                String value = HexFormat.of().formatHex(hash.digest());
                if (i == 0) original = value;
                if (original.equals(value) != (i < 2 || i == 6)) throw new AssertionError("HUD transition " + i);
                System.out.println("CHECK hud-live-" + i + " " + value);
            }
            // Force a page change at a non-word glyph offset, then return
            // to the first page. The single deferred batch must draw exactly
            // the same glyphs as three independent submissions.
            String separate = null;
            for (int i = 0; i < 2; i++) {
                Checks.settle(minecraft);
                minecraft.worldRenderer.setupScaledResolution();
                GLRenderer.disableState(State.DEPTH_TEST);
                minecraft.hudIngame.drawRect(0, 0, 220, 50, 0xff000000);
                if (i == 1) minecraft.font.startDrawingDeferred();
                GameSettings.FONT.value = Fonts.DEFAULT;
                minecraft.font.render("first", 5, 14).call();
                GameSettings.FONT.value = Fonts.UNICODE;
                minecraft.font.render("water", 50, 14).call();
                GameSettings.FONT.value = Fonts.DEFAULT;
                minecraft.font.render("last", 110, 14).call();
                if (i == 1) {
                    var font = (FontRendererDefault) minecraft.font;
                    var ranges = (List<?>) Scenario.field(font.getTessellator(), "renderRanges");
                    if (ranges.size() != 6
                            || !ranges.get(2).equals(5)
                            || !ranges.get(4).equals(5))
                        throw new AssertionError("missing mixed texture ranges " + ranges);
                    minecraft.font.draw(0);
                }
                GL41.glReadPixels(0, 0, width, height, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, pixels.clear());
                save(pixels, width, height, "font-pages-" + i);
                hash.update(pixels);
                String value = HexFormat.of().formatHex(hash.digest());
                if (i == 0) separate = value;
                else if (!value.equals(separate)) throw new AssertionError("glyph page offset");
                System.out.println("CHECK font-pages-" + i + " " + value);
            }
            // Only the isolated fixture owns these bindings. Do not rely
            // on a real keyboard or on host-dependent debug text pixels.
            var key = GameSettings.KEY_TOGGLE_TEXTURE_ATLAS;
            var source = key.getInputDevice();
            int code = key.getKeyCode();
            boolean debug = GameSettings.SHOW_DEBUG_SCREEN.value;
            try {
                GameSettings.SHOW_DEBUG_SCREEN.value = true;
                Checks.settle(minecraft);
                GameSettings.SHOW_DEBUG_SCREEN.value = false;
                key.bind(
                        new InputDevice() {
                            public boolean isPressed(int k) {
                                return true;
                            }

                            public boolean isPressEvent(int k) {
                                return false;
                            }

                            public boolean isReleaseEvent(int k) {
                                return false;
                            }

                            public boolean isKeyCodeValid(int k) {
                                return true;
                            }

                            public String getKeyName(int k) {
                                return "fixture";
                            }
                        },
                        1);
                if (!key.isPressed()) throw new AssertionError("atlas test binding");
                Checks.settle(minecraft);
                GL41.glReadPixels(0, 0, width, height, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, pixels.clear());
                save(pixels, width, height, "hud-atlas");
                // Fluid, clock, animated pack and instrument cells can have
                // different phases in another process. Draw the original HUD
                // against this same atlas without running another tick.
                var exact = new byte[pixels.remaining()];
                pixels.get(0, exact);
                String previous = System.getProperty("btaopt.audit.stockHud");
                try {
                    System.setProperty("btaopt.audit.stockHud", "true");
                    Checks.settle(minecraft);
                } finally {
                    if (previous == null) System.clearProperty("btaopt.audit.stockHud");
                    else System.setProperty("btaopt.audit.stockHud", previous);
                }
                GL41.glReadPixels(0, 0, width, height, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, pixels.clear());
                save(pixels, width, height, "hud-atlas-reference");
                if (ByteBuffer.wrap(exact).mismatch(pixels) != -1) throw new AssertionError("atlas mismatch");
                System.out.println("HUD_ATLAS rgba=" + exact.length + " matched=true");
            } finally {
                if (source == null) key.unbind();
                else key.bind(source, code);
                GameSettings.SHOW_DEBUG_SCREEN.value = debug;
            }
        } finally {
            GameSettings.FONT.value = oldFont;
            GameSettings.FPS_IN_OVERLAY.value = oldFps;
            GameSettings.VIGNETTE.value = oldVignette;
            minecraft.lingDebugFPS = oldDebug;
        }
    }
}
