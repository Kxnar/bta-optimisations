package fixture;

import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ButtonElement;
import net.minecraft.client.gui.ScreenMainMenu;
import net.minecraft.client.gui.ScreenPause;
import net.minecraft.client.player.controller.PlayerControllerSP;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.chunk.ChunkLoader;
import net.minecraft.core.world.pos.TilePos;
import org.lwjgl.opengl.GL41;

/** Time actual pause input through rendering and swapping the first complete title frame. */
public final class QuitTrial {
    private static final boolean ENABLED = Boolean.getBoolean("fixture.quitTrial");
    private static volatile int phase;
    private static final AtomicBoolean failed = new AtomicBoolean();
    private static long opened, clicked, returned, deadline;
    private static boolean idleOnReturn;
    private static long titleBegin, titleEnd;
    private static int interveningSwaps;
    private static Thread generator;
    private static ChunkLoader loader;

    public static boolean failWrite() {
        return phase >= 3
                && Boolean.getBoolean("fixture.writeFault")
                && Thread.currentThread().getName().equals("BTA region close")
                && failed.compareAndSet(false, true);
    }

    static boolean leaving() {
        return phase >= 3 && phase <= 5;
    }

    static int edits(Minecraft mc, boolean read) {
        int count = 0;
        for (int x = -4; x <= 4; x++)
            for (int z = -4; z <= 4; z++) {
                var pos = new TilePos(x * 16 + 8, 208 + ((x + 3 * z) & 7), z * 16 + 8);
                var marker = ((x ^ z) & 1) == 0 ? Blocks.BASALT : Blocks.STONE;
                if (read) {
                    if (mc.currentWorld.getBlockType(pos) != marker)
                        throw new AssertionError("lost quit edit " + count);
                } else if (!mc.currentWorld.setBlockTypeNotify(pos, marker))
                    throw new AssertionError("quit edit " + count);
                if (Boolean.getBoolean("fixture.cargo")) DenseScene.cargo(mc.currentWorld, pos, read);
                count++;
            }
        if (read && Boolean.getBoolean("fixture.cargo")) System.out.println("FIXTURE recovered signs=81 boats=81");
        return count;
    }

    public static void open(Minecraft mc) throws Exception {
        if (!ENABLED || phase != 0) throw new AssertionError("unexpected quit test");
        generator = (Thread) Scenario.field(mc.currentWorld.getChunkProvider(), "genThread");
        loader = mc.currentWorld.getLevelStorage().getChunkLoader(mc.currentWorld.dimension);
        if (edits(mc, false) != 81) throw new AssertionError("edit count");
        GL41.glFinish();
        deadline = System.nanoTime() + 30_000_000_000L;
        phase = 1;
        opened = System.nanoTime();
        mc.displayScreen(new ScreenPause());
    }

    public static void rendering(Object screen) {
        if (phase == 4 && screen instanceof ScreenMainMenu) titleBegin = System.nanoTime();
    }

    public static void rendered(Object screen) {
        if (phase == 1 && screen instanceof ScreenPause) phase = 2;
        if (phase == 4 && screen instanceof ScreenMainMenu) {
            titleEnd = System.nanoTime();
            phase = 5;
        }
    }

    public static void afterSwap() {
        if (phase == 0 || phase == 6) return;
        // Count swaps inside the handler too, including any loading screen.
        if (phase == 3 || phase == 4) interveningSwaps++;
        if (phase == 3) return;
        var mc = Minecraft.getMinecraft();
        try {
            if (System.nanoTime() > deadline) throw new AssertionError("quit transition timeout");
            if (phase == 2) {
                phase = 3;
                var pause = (ScreenPause) mc.currentScreen;
                ButtonElement button = pause.buttons.stream()
                        .filter(b -> b.id == 1)
                        .findFirst()
                        .orElseThrow();
                if (!button.enabled || !button.visible) throw new AssertionError("save button disabled");
                int x = button.xPosition + button.width / 2, y = button.yPosition + button.height / 2;
                GL41.glFinish();
                clicked = System.nanoTime();
                pause.mouseClicked(x, y, 0);
                returned = System.nanoTime();
                idleOnReturn = Scenario.writesIdle() && !loader.isSaving() && !generator.isAlive();
                if (!(mc.currentScreen instanceof ScreenMainMenu) || mc.currentWorld != null)
                    throw new AssertionError("save and quit did not reach menu");
                phase = 4;
            } else if (phase == 5) {
                phase = 6;
                GL41.glFinish();
                long title = System.nanoTime();
                if (!(mc.currentScreen instanceof ScreenMainMenu) || mc.currentWorld != null)
                    throw new AssertionError("wrong title frame");
                if (Lifecycle.ENABLED) Lifecycle.verifyQuit();
                boolean idle = Scenario.writesIdle() && !loader.isSaving() && !generator.isAlive();
                if (!Lifecycle.ENABLED) generator.join(5000);
                while (!Lifecycle.ENABLED
                        && (!Scenario.writesIdle() || loader.isSaving())
                        && System.nanoTime() < deadline) Thread.sleep(1);
                if (generator.isAlive() || !Lifecycle.ENABLED && !Scenario.writesIdle())
                    throw new AssertionError("background close");
                if (Boolean.getBoolean("fixture.writeFault")) {
                    try {
                        mc.startWorld("Trial");
                        throw new AssertionError("failed publication allowed reopen");
                    } catch (IllegalStateException failure) {
                        if (!"Final region write failed".equals(failure.getMessage())) throw failure;
                        System.out.println("FIXTURE failed write blocked reopen");
                    }
                    try {
                        mc.getSaveFormat().deleteSave("Trial");
                        throw new AssertionError("failed publication allowed deletion");
                    } catch (IllegalStateException failure) {
                        if (!"Final region write failed".equals(failure.getMessage())) throw failure;
                        System.out.println("FIXTURE failed write blocked deletion");
                    }
                    mc.shutdown();
                    return;
                }
                if (Boolean.getBoolean("fixture.exitAtMenu")) {
                    System.out.println("FIXTURE shutdown from menu click_ns=" + clicked + " menu_ns=" + title);
                    mc.shutdown();
                    return;
                }
                long start = System.nanoTime();
                mc.playerController = new PlayerControllerSP(mc);
                mc.startWorld("Trial");
                mc.displayScreen(null);
                int count = edits(mc, true);
                long end = System.nanoTime();
                if (Lifecycle.ENABLED) {
                    try {
                        long forced = (long) Class.forName("dev.kxnar.bta.save.WorldCloser")
                                .getMethod("lastForced")
                                .invoke(null);
                        if (forced != 0) {
                            if (forced < clicked || forced > end)
                                throw new AssertionError("force barrier outside close");
                            System.out.println("LIFE force_ns=" + (forced - clicked));
                        }
                    } catch (ClassNotFoundException | NoSuchMethodException earlier) {
                        /* stock or older build */
                    }
                    if (titleBegin < returned || titleEnd < titleBegin || title < titleEnd)
                        throw new AssertionError("menu render outside transition");
                    System.out.println("LIFE menu_begin_ns=" + (titleBegin - clicked) + " menu_end_ns="
                            + (titleEnd - clicked) + " earlier_swaps=" + interveningSwaps);
                    if (Lifecycle.lastWrite < clicked) throw new AssertionError("no committed final writes");
                    System.out.println("LIFE last_write_ns=" + (Lifecycle.lastWrite - clicked) + " click_reopened_ns="
                            + (end - clicked));
                }
                System.out.println("QUIT open=" + (title - opened) + " click=" + (title - clicked) + " return="
                        + (returned - clicked) + " idleReturn=" + idleOnReturn + " idleTitle=" + idle + " reopen="
                        + (end - start) + " edits=" + count);
                mc.shutdown();
            }
        } catch (Throwable error) {
            phase = 6;
            error.printStackTrace();
            mc.shutdown();
        }
    }
}
