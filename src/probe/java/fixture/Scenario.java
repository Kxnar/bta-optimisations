package fixture;

import com.sun.management.ThreadMXBean;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Lock;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScreenMainMenu;
import net.minecraft.client.player.controller.PlayerControllerSP;
import net.minecraft.client.util.helper.ScreenShot;
import net.minecraft.core.player.gamemode.Gamemodes;
import net.minecraft.core.world.chunk.ChunkLoaderRegionAsync;
import net.minecraft.core.world.settings.WorldConfiguration;
import net.minecraft.core.world.type.WorldTypeGroups;
import net.minecraft.core.world.type.WorldTypes;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL41;

public final class Scenario {
    private static final boolean terrain = Boolean.getBoolean("fixture.overworld");
    private static final boolean verify = Boolean.getBoolean("fixture.verify") && !terrain;
    private static int state, frame, quiet, y;
    private static final boolean steady = Boolean.getBoolean("fixture.steady");
    private static final int steadyFrames = Integer.getInteger("fixture.steadyFrames", 4096);
    private static int stableStart, stableTicks, dirtySamples;
    private static long begin, allocated;
    private static final ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static boolean reopen;
    private static final int distance = Integer.getInteger("fixture.distance", 8);
    private static final int scale = Math.max(1, (distance * distance + 63) / 64);
    private static final boolean longReplay = steady && Boolean.getBoolean("fixture.longReplay");
    private static final long[] times = new long[Travel.ENABLED ? 96000 : longReplay ? 240000 : 55000 * scale];

    private static final ClassValue<Map<String, Field>> fields = new ClassValue<>() {
        protected Map<String, Field> computeValue(Class<?> type) {
            return new ConcurrentHashMap<>();
        }
    };

    static Object field(Object target, String name) throws Exception {
        var cache = fields.get(target.getClass());
        Field f = cache.get(name);
        if (f != null) return f.get(target);
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                f = type.getDeclaredField(name);
            } catch (NoSuchFieldException next) {
                continue;
            }
            f.setAccessible(true);
            cache.put(name, f);
            return f.get(target);
        }
        throw new NoSuchFieldException(name);
    }

    private static boolean pending(Object provider) throws Exception {
        var prepared = (Map<?, ?>) field(provider, "preparedUndecoratedChunks");
        synchronized (prepared) {
            if (!prepared.isEmpty()) return true;
        }
        var decoration = (Set<?>) field(provider, "positionsToCheckIfCanDecorate");
        synchronized (decoration) {
            return !decoration.isEmpty();
        }
    }

    private static Lock writeLock;
    private static Queue<?> writes;

    static boolean writesIdle() throws Exception {
        if (writeLock == null) {
            Field lock = ChunkLoaderRegionAsync.class.getDeclaredField("lockChunksToSave");
            Field queue = ChunkLoaderRegionAsync.class.getDeclaredField("chunksToSave");
            lock.setAccessible(true);
            queue.setAccessible(true);
            writeLock = (Lock) lock.get(null);
            writes = (Queue<?>) queue.get(null);
        }
        if (!writeLock.tryLock()) return false;
        try {
            return writes.isEmpty();
        } finally {
            writeLock.unlock();
        }
    }

    private static String saveQueue() throws Exception {
        Field queue = ChunkLoaderRegionAsync.class.getDeclaredField("chunksToSave");
        queue.setAccessible(true);
        return queue.get(null).getClass().getName();
    }

    public static boolean active() {
        return state == 1;
    }

    private static int menuFrames;

    public static void step() {
        Minecraft mc = Minecraft.getMinecraft();
        if (state == -1 || mc == null || !mc.running) return;
        try {
            if (state == 0) {
                if (!(mc.currentScreen instanceof ScreenMainMenu)) return;
                if (Boolean.getBoolean("fixture.resizeCheck") && ++menuFrames <= 200) {
                    if (menuFrames == 20) mc.gameWindow.setWindowSize(960, 540);
                    if (menuFrames == 100) mc.gameWindow.setWindowSize(854, 480);
                    if (menuFrames == 70 || menuFrames == 170) {
                        int w = mc.gameWindow.getWidthPixels(), h = mc.gameWindow.getHeightPixels();
                        if (w != (menuFrames == 70 ? 960 : 854) || h != (menuFrames == 70 ? 540 : 480))
                            throw new AssertionError("window resize " + w + "x" + h);
                        var data = BufferUtils.createByteBuffer(w * h * 4);
                        GL41.glReadPixels(0, 0, w, h, 6408, 5121, data);
                        try (var stream = new FileOutputStream("menu-" + w + ".rgba")) {
                            while (data.hasRemaining()) stream.getChannel().write(data);
                        }
                        System.out.println("FIXTURE menu resize=" + w + "x" + h);
                        if (w == 854) {
                            var file = new File("screenshots");
                            ScreenShot.saveScreenshot(mc, mc.getMinecraftDir(), w, h);
                            for (int attempt = 0; attempt < 12; attempt++) {
                                GL41.glFinish();
                                if (ScreenShot.tickScreenShot() != null) break;
                            }
                            var names = file.listFiles((dir, name) -> name.endsWith(".png"));
                            if (names == null || names.length != 1) throw new AssertionError("screenshot missing");
                            var shot = ImageIO.read(names[0]);
                            for (int row = 0; row < h; row++)
                                for (int col = 0; col < w; col++) {
                                    int index = ((h - 1 - row) * w + col) * 4;
                                    int expected = ((data.get(index) & 255) << 16)
                                            | ((data.get(index + 1) & 255) << 8)
                                            | (data.get(index + 2) & 255);
                                    if ((shot.getRGB(col, row) & 0xffffff) != expected)
                                        throw new AssertionError("screenshot pixel " + col + "," + row);
                                }
                            System.out.println("FIXTURE screenshot matched=" + w * h);
                        }
                    }
                    return;
                }
                state = -1;
                Path root = mc.getMinecraftDir().toPath().toRealPath();
                if (!root.equals(Path.of("").toRealPath())
                        || !Files.readString(root.resolve(".fixture")).equals(System.getProperty("fixture.key")))
                    throw new IllegalStateException("Not a disposable world");
                reopen = Boolean.getBoolean("fixture.reopen");
                System.out.println("FIXTURE title ms="
                        + ManagementFactory.getRuntimeMXBean().getUptime());
                if (Boolean.getBoolean("fixture.atlasTrial")) {
                    new Checks().atlas();
                    for (int pass = 0; pass < 4; ++pass) {
                        List<Throwable> errors = new ArrayList<>();
                        GL41.glFinish();
                        long t = System.nanoTime();
                        long bytes = bean.getCurrentThreadAllocatedBytes();
                        mc.textureManager.refreshTextures(errors);
                        GL41.glFinish();
                        long dt = System.nanoTime() - t;
                        long used = bean.getCurrentThreadAllocatedBytes() - bytes;
                        if (!errors.isEmpty()) throw new AssertionError(errors.toString());
                        System.out.println("ATLAS-TRIAL " + pass + " " + dt + " " + used);
                        new Checks().atlas();
                    }
                }
                if (verify) {
                    new Checks().atlas();
                    new Checks().climate();
                    new Checks().blockTables();
                    new Checks().sound();
                    AudioCheck.verify(mc);
                    new Checks().region();
                    new Checks().terrain();
                    List<Throwable> errors = new ArrayList<>();
                    mc.textureManager.refreshTextures(errors);
                    if (!errors.isEmpty()) throw new AssertionError(errors.toString());
                    new Checks().atlas();
                    if (Boolean.getBoolean("fixture.packs")) {
                        PackCheck.verify(mc);
                        LanguageCheck.verify(mc);
                    }
                }
                mc.displayScreen(null);
                if (Lifecycle.ENABLED) Lifecycle.start();
                if (PipelineTrace.ENABLED) PipelineTrace.begin();
                if (reopen) {
                    mc.playerController = new PlayerControllerSP(mc);
                    mc.startWorld("Trial");
                } else {
                    WorldConfiguration config = new WorldConfiguration();
                    config.setWorldName("Trial");
                    if (RenderRoute.ENABLED) {
                        config.setGamemode(Gamemodes.CREATIVE);
                        System.out.println("FIXTURE route mode=creative");
                    }
                    config.setNumericSeed(Long.getLong("fixture.seed", 12345L));
                    if (!Boolean.getBoolean("fixture.overworld"))
                        config.setWorldTypeGroup(new WorldTypeGroups.Group(WorldTypes.FLAT));
                    if (Boolean.getBoolean("fixture.shortWorld"))
                        config.setWorldTypeGroup(new WorldTypeGroups.Group(WorldTypes.OVERWORLD_DEFAULT));
                    if (verify) {
                        config.getSpawnerConfig().setPassiveSpawning(false);
                        config.getSpawnerConfig().setHostileSpawning(false);
                    }
                    mc.createAndStartWorld(config);
                }
                mc.displayScreen(null);
                if (Boolean.getBoolean("fixture.nativeSpawn")) {
                    y = (int) mc.thePlayer.y;
                } else {
                    if (Boolean.getBoolean("fixture.overworld")) {
                        mc.thePlayer.moveTo(8.5, 252, 8.5, 0, 20);
                        mc.currentWorld.getChunkFromChunkCoords(0, 0);
                    }
                    y = mc.currentWorld.getHeightValue(8, 8);
                    mc.thePlayer.moveTo(8.5, y, 8.5, 0, 20);
                    mc.renderGlobal.resortChunks(8, y, 8);
                }
                if (RenderRoute.ENABLED) RenderRoute.anchor(y);
                System.out.println("FIXTURE open " + y + " "
                        + field(mc.renderGlobal, "dirtyChunks").getClass());
                if (verify) new Checks().columns(mc);
                if (Lifecycle.ENABLED) Lifecycle.entered(mc);
                if (StreamAudit.ENABLED) StreamAudit.start(mc.currentWorld);
                state = 1;
                allocated = bean.getCurrentThreadAllocatedBytes();
                if (Travel.ENABLED) RenderRoute.window(1);
                begin = System.nanoTime();
                if (Boolean.getBoolean("fixture.jitProfile")) System.out.println("JIT begin=" + Instant.now());
                if (!steady && !RenderRoute.ENABLED && TerrainTimers.ENABLED) TerrainTimers.start();
                return;
            }
            if (verify) mc.currentWorld.setWorldTime(0);
            long now = System.nanoTime();
            times[frame++] = now - begin;
            var dirty = (List<?>) field(mc.renderGlobal, "dirtyChunks");
            if (verify) {
                Checks.edits(mc, frame);
                if (frame % 37 == 0) Checks.audit(mc, dirty);
            }
            var provider = mc.currentWorld.getChunkProvider();
            var worker = field(provider, "genThread");
            var queue = (List<?>) field(worker, "chunkQueueSet");
            int queued;
            synchronized (queue) {
                queued = queue.size();
            }
            if (PipelineTrace.ENABLED) PipelineTrace.sample(queue, provider);
            int light = mc.currentWorld.getLightingEngine().pendingUpdates();
            boolean drained = dirty.isEmpty()
                    && queued == 0
                    && light == 0
                    && ((AtomicBoolean) field(worker, "sleeping")).get()
                    && ((Thread) worker).getState() == Thread.State.TIMED_WAITING
                    && !pending(provider)
                    && writesIdle();
            if (drained && Travel.ENABLED) drained = Travel.full(provider);
            quiet = drained ? quiet + 1 : 0;
            if (frame == 1) System.out.println("FIXTURE requests=" + queue.getClass() + " save=" + saveQueue());
            if (quiet == 1 && !RenderRoute.measuring())
                System.out.println("FIXTURE drained " + provider.getInfoString() + " ticks=" + mc.ticksRan);
            if (frame % 120 == 1)
                System.out.printf(
                        "FIXTURE frame=%d dirty=%d light=%d requests=%d %s%n",
                        frame, dirty.size(), light, queued, provider.getInfoString());
            if (DrainTrace.enabled
                    && DrainTrace.sample(frame, mc.ticksRan, dirty.size(), light, queued, quiet)
                    && frame < 28000) return;
            // An eight-turn route times 16,384 swaps in addition to the
            // initial load and final drain. Give it the same watchdog as
            // the long steady window, retaining every frame and both gates.
            boolean extended = steady && steadyFrames > 4096 || RenderRoute.ENABLED && RenderRoute.N > 4096;
            int frameLimit = UploadTrial.ENABLED || extended ? 52000 : 28000;
            long limit = extended || UploadTrial.ENABLED || DrainTrace.enabled ? 100_000_000_000L : 60_000_000_000L;
            if (longReplay) {
                frameLimit = times.length;
                limit = 300_000_000_000L;
            } else if (Travel.ENABLED) {
                frameLimit = times.length;
                limit = 180_000_000_000L;
                if (quiet == 180 && Travel.advance(mc, provider, frame, now - begin)) {
                    quiet = 0;
                    return;
                }
            } else {
                frameLimit *= scale;
                limit *= scale;
            }
            if (DenseScene.prepare(mc, quiet)) {
                quiet = 0;
                return;
            }
            if (RenderRoute.ENABLED && RenderRoute.advance(mc, frame, quiet, times)) {
                if (frame >= frameLimit || now - begin >= limit) throw new AssertionError("route timeout");
                quiet = 0;
                return;
            }
            if (steady && frame < frameLimit && now - begin < limit) {
                if (stableStart == 0 && quiet >= 180) {
                    stableStart = frame;
                    RenderRoute.window(MovingReplay.ENABLED ? 2 : 1);
                    if (TerrainTimers.ENABLED) TerrainTimers.start();
                    stableTicks = mc.ticksRan;
                    System.out.println("STABLE start=" + stableStart + " length=" + steadyFrames);
                }
                if (stableStart != 0) {
                    int elapsed = frame - stableStart;
                    if (MovingReplay.ENABLED) MovingReplay.step(mc, provider, elapsed);
                    int length = UploadTrial.ENABLED ? UploadTrial.WINDOW * UploadTrial.ORDER.length() : steadyFrames;
                    if (UploadTrial.ENABLED) UploadTrial.boundary(elapsed, mc.ticksRan, drained);
                    if (elapsed > 0 && elapsed <= length && !drained) dirtySamples++;
                    if (elapsed < length) return;
                    if (elapsed == length) {
                        RenderRoute.window(0);
                        if (TerrainTimers.ENABLED) TerrainTimers.finish();
                        System.out.println("STABLE ticks=" + (mc.ticksRan - stableTicks) + " dirty=" + dirtySamples);
                        // A new continuous clean interval is required after the measurement.
                        quiet = 0;
                        return;
                    }
                }
            }
            if (quiet >= 180 || frame >= frameLimit || now - begin >= limit) {
                if (Lifecycle.ENABLED) Lifecycle.finish();
                if (StreamAudit.ENABLED) StreamAudit.finish();
                if (DrainTrace.enabled) DrainTrace.finish();
                if (PipelineTrace.ENABLED) PipelineTrace.finish();
                if (!steady && !RenderRoute.ENABLED && TerrainTimers.ENABLED) TerrainTimers.finish();
                state = -1;
                if (quiet < 180) throw new AssertionError("backlog at timeout");
                System.out.println("FIXTURE idle generation=parked writes=0 pending=0");
                if (verify) {
                    if (Boolean.getBoolean("fixture.legacyClock")) LegacyClock.scene(mc);
                    else new Checks().scene(mc);
                    TickAudit.verify(mc);
                    new Checks().uploads(mc);
                    new Checks().reads(mc);
                    new Checks().entities(mc);
                    new Checks().recipes();
                    new Checks().weather(mc);
                    new Checks().lighting(mc);
                    LightTrace.verify(mc);
                    new Checks().particles(mc);
                    new Checks().guide();
                    new Checks().spawning(mc);
                    new Checks().saveBarrier(mc);
                    new Checks().collision(mc);
                    new Checks().bands(mc);
                    WorldReadCheck.run(mc);
                    new Checks().meshes(mc);
                    PortalCheck.verify(mc, false);
                    CloneCheck.verify(mc);
                    ItemModelsCheck.verify();
                    DropTrial.run(mc, false);
                    FontTrial.verify(mc);
                    SweepTrial.run(mc, false);
                }
                if (Boolean.getBoolean("fixture.angles")) {
                    AngleCheck.run(mc);
                    ParticleFrames.check(mc);
                    ContainerCheck.run(mc);
                }
                if (verify || Boolean.getBoolean("fixture.frameTrial")) FrameTrial.run(mc, !verify);
                if (verify || Boolean.getBoolean("fixture.pathTrial")) PathTrial.run(mc, !verify);
                if (verify || Boolean.getBoolean("fixture.mixedTrial")) MixedTrial.run(mc, !verify);
                if (verify || Boolean.getBoolean("fixture.deadlineTrial")) ScheduleTrial.run(mc, !verify);
                if (verify || Boolean.getBoolean("fixture.pendingTrial")) PendingTrial.run(mc, !verify);
                if (verify || Boolean.getBoolean("fixture.fluidTrial")) FluidTrial.run(mc, !verify);
                if (verify || Boolean.getBoolean("fixture.packetTrial")) PacketTrial.run(mc, !verify);
                if (verify || Boolean.getBoolean("fixture.sectionTrial")) SectionTrial.run(mc, !verify);
                if (Boolean.getBoolean("fixture.sweepTrial")) SweepTrial.run(mc, true);
                if (Boolean.getBoolean("fixture.fontTrial")) FontTrial.trial(mc);
                if (Boolean.getBoolean("fixture.biomeTrial")) BiomeTrial.run();
                if (Boolean.getBoolean("fixture.lightTrial")) LightTrace.trial(mc);
                if (Boolean.getBoolean("fixture.dropTrial")) DropTrial.run(mc, true);
                if (Boolean.getBoolean("fixture.viewTrial")) ViewTrial.measure(mc);
                if (Boolean.getBoolean("fixture.portalTrial")) PortalCheck.verify(mc, true);
                if (Boolean.getBoolean("fixture.closeTrial")) Checks.reopen(mc);
                if (Boolean.getBoolean("fixture.checkExit"))
                    System.out.println("FIXTURE stock exit edits=" + QuitTrial.edits(mc, true));
                if (Boolean.getBoolean("fixture.dimensions")) TransitionCheck.run(mc);
                if (MeshTrial.ENABLED) MeshTrial.measure(mc);
                if (terrain && (Boolean.getBoolean("fixture.verify") || Boolean.getBoolean("fixture.densityBench")))
                    new Checks().generation(mc);
                if (Boolean.getBoolean("fixture.verify")) LookupRace.verify(mc);
                if (Boolean.getBoolean("fixture.terrainViews")) TerrainViews.run(mc);
                if (terrain && Boolean.getBoolean("fixture.verify"))
                    System.out.println("FIXTURE OpenGL43=" + GL.getCapabilities().OpenGL43);
                if (terrain && Boolean.getBoolean("fixture.verify")) TerrainRace.check(mc);
                if (terrain && Boolean.getBoolean("fixture.verify")) TerrainStages.run(mc);
                if (Boolean.getBoolean("fixture.population")) TerrainCheck.population(mc);
                if (System.getProperty("fixture.saves") != null)
                    SaveTrial.run(mc, "async".equals(System.getProperty("fixture.saves")));
                if (Boolean.getBoolean("fixture.regionTrial")) RegionTrial.run(mc);
                if (Boolean.getBoolean("fixture.terrainTrial")) TerrainCheck.trial(mc);
                System.out.println("FIXTURE threadBytes=" + (bean.getCurrentThreadAllocatedBytes() - allocated));
                Files.write(
                        Path.of("frames.txt"),
                        Arrays.stream(times, 0, frame).mapToObj(Long::toString).toList());
                if (Travel.ENABLED) RenderRoute.window(0);
                System.out.println("FIXTURE complete frames=" + frame + " quiet=" + quiet);
                if (Boolean.getBoolean("fixture.quitTrial")) QuitTrial.open(mc);
                else mc.shutdown();
            }
        } catch (Throwable e) {
            state = -1;
            e.printStackTrace();
            mc.shutdown();
        }
    }
}
