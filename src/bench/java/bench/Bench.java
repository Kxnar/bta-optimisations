package bench;

import bench.mixin.Compiled;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import javax.management.ObjectName;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ButtonElement;
import net.minecraft.client.gui.Screen;
import net.minecraft.client.gui.ScreenMainMenu;
import net.minecraft.client.gui.ScreenPause;
import net.minecraft.client.gui.ScreenPhotoMode;
import net.minecraft.client.gui.chat.ScreenChat;
import net.minecraft.client.gui.guidebook.ScreenGuidebook;
import net.minecraft.client.gui.options.ScreenOptions;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.player.controller.PlayerControllerSP;
import net.minecraft.client.render.OpenGLHelper;
import net.minecraft.client.render.terrain.ChunkRenderer;
import net.minecraft.client.util.helper.ScreenShot;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.entity.TileEntityChest;
import net.minecraft.core.entity.EntityItem;
import net.minecraft.core.entity.animal.MobPig;
import net.minecraft.core.item.ItemStack;
import net.minecraft.core.item.Items;
import net.minecraft.core.player.gamemode.Gamemodes;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.provider.ChunkProviderThreaded;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.settings.WorldConfiguration;
import net.minecraft.core.world.type.WorldType;
import net.minecraft.core.world.type.WorldTypeGroups;
import net.minecraft.core.world.type.WorldTypes;

/**
 * Wall clock benchmark. The same world distance and the same seconds for every
 * client, so a faster renderer cannot shrink its own workload.
 *
 * fill    world open until every column and section in range is meshed
 * still   standing at spawn, camera turning once
 * fly     constant speed flight into ungenerated terrain
 * jump    teleport to fresh terrain until every section in range is meshed
 * glide   the player flies by themselves with the forward key held, see {@link Glide}
 */
public final class Bench {
    private static final int RD = Integer.getInteger("bench.rd", 12);
    private static final double SPEED = Double.parseDouble(System.getProperty("bench.speed", "40"));
    private static final long STILL = Long.getLong("bench.still", 10) * 1_000_000_000L;
    private static final long FLY = Long.getLong("bench.fly", 20) * 1_000_000_000L;
    private static final long TITLE = Long.getLong("bench.title", 3) * 1_000_000_000L;
    private static final long GLIDE = Long.getLong("bench.glide", 0) * 1_000_000_000L;
    private static final int JUMPS = Integer.getInteger("bench.jumps", 2);
    /** Fly back and forth, and check the world's lists against its columns at the end. */
    private static final boolean SWING = Boolean.getBoolean("bench.swing");
    /** Take this many pictures twice, with and without BTA's separate full screen passes. */
    private static final int PAIRS = Integer.getInteger("bench.pairs", 0);
    /** Pictures of menus instead of measurements. */
    private static final boolean TOUR = Boolean.getBoolean("bench.tour");

    private static final boolean SHOTS = Boolean.getBoolean("bench.shots") || PAIRS > 0 || TOUR;
    /** Print a checksum of all textures on the title screen. */
    private static final boolean TEXTURES = Boolean.getBoolean("bench.textures");

    private static final long LIMIT = Long.getLong("bench.limit", 240) * 1_000_000_000L;

    /** Write all loaded blocks and light to this file at the end. */
    private static final String DUMP = System.getProperty("bench.dump", "");
    /** Open this save instead of a new world. */
    private static final String OPEN = System.getProperty("bench.open", "");
    /** Name of a constant in WorldTypes, and the dimension to go to. */
    private static final String WORLD = System.getProperty("bench.world", "");
    /** Arrive this many blocks away from the usual place, so columns are made in another order. */
    private static final int SHIFT = Integer.getInteger("bench.shift", 0);

    private static final int TIME = Integer.getInteger("bench.time", 6000);
    /** Survival mode with a full hotbar, and items and animals in front of the camera. */
    private static final boolean KIT = Boolean.getBoolean("bench.kit");

    private static final int DIMENSION = Integer.getInteger("bench.dim", 0);
    /** While standing, give the window another size five times a second, and go to full screen and back. */
    private static final boolean RESIZE = Boolean.getBoolean("bench.resize");

    private static final int[][] SIZES = {
        {1280, 720}, {801, 533}, {1600, 900}, {320, 240}, {1024, 1}, {1279, 719}, {640, 900}
    };
    private static int resized;

    private static int state;
    private static long open, phase, last;
    private static double px, py, pz;
    private static long[] times = new long[1 << 21];
    private static int n;
    private static int jump, quiet;
    private static long half, ninety;
    private static double holes;
    private static int samples;
    private static long sampleAt;
    private static int updates;
    private static boolean settledDown, settledDown2, moved, filled;
    private static final long WARM = Long.getLong("bench.warm", 0) * 1_000_000_000L;

    private static Field find(Class<?> c, String name) throws Exception {
        for (; c != null; c = c.getSuperclass())
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException e) {
            }
        throw new NoSuchFieldException(name);
    }

    private static Field dirtyField, slots, loadedField;

    private static int loaded(Minecraft minecraft) throws Exception {
        var provider = minecraft.currentWorld.getChunkProvider();
        // Only the default one of BTA's three providers has this.
        if (!(provider instanceof ChunkProviderThreaded)) return -1;
        if (loadedField == null) loadedField = find(provider.getClass(), "loadedChunks");
        return ((Map<?, ?>) loadedField.get(provider)).size();
    }
    /** Sections in range whose current position has not been meshed yet. */
    private static int missing(Minecraft minecraft) throws Exception {
        if (slots == null) slots = find(minecraft.renderGlobal.getClass(), "chunkRenderers");
        int k = 0;
        for (ChunkRenderer r : (ChunkRenderer[]) slots.get(minecraft.renderGlobal))
            if (!((Compiled) r).bench$compiled()) k++;
        return k;
    }

    private static int cursor, counted;
    /**
     * The same a part at a time, one per frame, or it would make every twentieth frame longer.
     * Returns -1 until it has seen all of them.
     */
    private static int glance(Minecraft minecraft) throws Exception {
        if (slots == null) slots = find(minecraft.renderGlobal.getClass(), "chunkRenderers");
        var all = (ChunkRenderer[]) slots.get(minecraft.renderGlobal);
        int end = Math.min(all.length, cursor + 1024);
        for (; cursor < end; cursor++) if (!((Compiled) all[cursor]).bench$compiled()) counted++;
        if (cursor < all.length) return -1;
        int found = counted;
        cursor = counted = 0;
        return found;
    }

    private static int dirty(Minecraft minecraft) throws Exception {
        if (dirtyField == null) dirtyField = find(minecraft.renderGlobal.getClass(), "dirtyChunks");
        return ((List<?>) dirtyField.get(minecraft.renderGlobal)).size();
    }

    private static int total() {
        return (2 * RD + 1) * (2 * RD + 1) * 16;
    }

    private static void begin(int next) {
        if (Boolean.getBoolean("bench.heap") && next >= 2 && next <= 5) heap(state);
        if (Parts.ON)
            try {
                System.out.println("BENCH stock after=" + state + " "
                        + Class.forName("dev.kxnar.bta.world.ChunkMemoryPool")
                                .getMethod("stats")
                                .invoke(null));
            } catch (Throwable absent) {
                /* another version */
            }
        state = next;
        phase = last = System.nanoTime();
        n = 0;
        Sampler.clear();
        usage = Sampler.usage();
        sched = sched();
        holes = 0;
        samples = 0;
        quiet = 0;
        half = ninety = first = latest = 0;
        cursor = counted = 0;
        profile(next == 3 ? 2 : 0);
    }

    private static long first, latest;
    /** What fills the heap, live and dead. */
    private static void heap(int after) {
        try {
            var text = (String) ManagementFactory.getPlatformMBeanServer()
                    .invoke(
                            new ObjectName("com.sun.management:type=DiagnosticCommand"),
                            "gcClassHistogram",
                            new Object[] {new String[0]},
                            new String[] {String[].class.getName()});
            System.out.println("BENCH heap after=" + after);
            text.lines().limit(32).forEach(l -> System.out.println("BENCH heap " + l));
        } catch (Exception e) {
            System.out.println("BENCH heap " + e);
        }
    }

    private static Method window;
    private static boolean absent;
    /** Our Vulkan renderer collects separate pass timings for a window. Other clients do not have one. */
    private static void profile(int i) {
        if (absent) return;
        try {
            if (window == null)
                window = Class.forName("dev.kxnar.bta.vulkan.FrameStats").getMethod("window", int.class);
            window.invoke(null, i);
        } catch (Throwable thrown) {
            absent = true;
        }
    }

    /** Nanoseconds the game thread has run, and has been ready to run without getting a processor. */
    private static long[] sched() {
        try {
            String[] f = Files.readString(Path.of("/proc/thread-self/schedstat"))
                    .trim()
                    .split(" ");
            return new long[] {Long.parseLong(f[0]), Long.parseLong(f[1])};
        } catch (Exception elsewhere) {
            return new long[2];
        }
    }

    private static long[] sched = new long[2], usage = new long[3];

    private static void frames(String name, long now) {
        long[] ran = sched(), used = Sampler.usage();
        long[] dt = Arrays.copyOf(times, n);
        Arrays.sort(dt);
        double s = (now - phase) / 1e9;
        long sum = 0;
        int over = 0;
        // Share of the time that passed in frames a 60 Hz player would notice.
        int soon = 0;
        double late = 0;
        for (long t : dt)
            if (t > 16_666_667L) {
                soon++;
                late += t;
            }
        int worst = Math.max(1, n / 100);
        for (int i = n - worst; i < n; i++) sum += dt[i];
        int twentieth = Math.max(1, n / 20);
        long sum5 = 0;
        for (int i = n - twentieth; i < n; i++) sum5 += dt[i];
        for (long t : dt) if (t > 33_333_333L) over++;
        System.out.printf(
                Locale.ROOT,
                "BENCH %s fps=%.1f low1=%.1f low5=%.1f p50=%.3f p95=%.3f p99=%.3f max=%.1f over16=%d over33=%d"
                        + " late=%.1f%% cpu=%.0f%% queued=%.0f%% others=%.1f faults=%d n=%d s=%.2f holes=%.4f%n",
                name,
                n / s,
                1e9 * worst / sum,
                1e9 * twentieth / sum5,
                dt[n / 2] / 1e6,
                dt[(int) (n * .95)] / 1e6,
                dt[(int) (n * .99)] / 1e6,
                dt[n - 1] / 1e6,
                soon,
                over,
                late / (now - phase) * 100,
                (ran[0] - sched[0]) / (s * 1e7),
                (ran[1] - sched[1]) / (s * 1e7),
                (used[0] - usage[0] - used[1] + usage[1]) / 100. / s,
                used[2] - usage[2],
                n,
                s,
                samples == 0 ? 0 : holes / samples);
        Parts.report(name, times, n, state);
    }

    private static void put(Minecraft minecraft, double x, double y, double z, double yaw, double pitch) {
        minecraft.thePlayer.xd = minecraft.thePlayer.yd = minecraft.thePlayer.zd = 0;
        minecraft.thePlayer.moveTo(x, y, z, (float) yaw, (float) pitch);
        minecraft.thePlayer.xo = x;
        minecraft.thePlayer.yo = y;
        minecraft.thePlayer.zo = z;
    }

    private static void kit(Minecraft minecraft) {
        var player = minecraft.thePlayer;
        player.setGamemode(Gamemodes.SURVIVAL);
        var things = new ItemStack[] {
            new ItemStack(Blocks.ICE, 3),
            new ItemStack(Blocks.GLASS_TINTED, 7),
            new ItemStack(Blocks.TORCH_COAL, 64),
            new ItemStack(Items.TOOL_SWORD_DIAMOND),
            new ItemStack(Items.TOOL_PICKAXE_IRON),
            new ItemStack(Blocks.GRASS, 12),
            new ItemStack(Items.FOOD_APPLE, 2)
        };
        things[4].setMetadata(60);
        for (int i = 0; i < things.length; i++) player.inventory.setItem(i, things[i]);
        // All around, so that every view has some of them.
        for (int i = 0; i < 12; i++) {
            double a = i * Math.PI / 6;
            var item = new EntityItem(
                    minecraft.currentWorld,
                    px - 5 * Math.sin(a),
                    py - 1.5,
                    pz + 5 * Math.cos(a),
                    things[i % things.length].copy());
            minecraft.currentWorld.entityJoinedWorld(item);
            var pig = new MobPig(minecraft.currentWorld);
            double x = px - 9 * Math.sin(a + .2), z = pz + 9 * Math.cos(a + .2);
            pig.moveTo(
                    x, minecraft.currentWorld.getHeightValue((int) Math.floor(x), (int) Math.floor(z)), z, 30 * i, 0);
            minecraft.currentWorld.entityJoinedWorld(pig);
        }
    }

    private static boolean wanted;
    /** Everything in a loaded column must be on the world's lists once, and belong to that world. */
    private static void lists(Minecraft minecraft) throws Exception {
        var world = minecraft.currentWorld;
        var tiles = new IdentityHashMap<Object, Integer>();
        for (Object t : world.tileEntityList) tiles.merge(t, 1, Integer::sum);
        var entities = new IdentityHashMap<Object, Integer>();
        for (Object e : world.entities) entities.merge(e, 1, Integer::sum);
        var ids = new HashSet<Integer>();
        int n = 0, m = 0, twice = 0, missing = 0, foreign = 0, same = 0;
        var provider = world.getChunkProvider();
        for (Object value :
                ((Map<?, ?>) find(provider.getClass(), "loadedChunks").get(provider)).values()) {
            var chunk = (Chunk) value;
            for (var tile : chunk.tileEntityMap.values()) {
                n++;
                int k = tiles.getOrDefault(tile, 0);
                if (k == 0) missing++;
                if (k > 1) twice++;
                if (tile.worldObj != world || tile.isInvalid()) foreign++;
            }
            for (int i = 0; i < 16; i++)
                for (var entity : chunk.getSection(i).entities) {
                    m++;
                    int k = entities.getOrDefault(entity, 0);
                    if (k == 0) missing++;
                    if (k > 1) twice++;
                    if (entity.world != world) foreign++;
                }
        }
        for (var entity : world.entities) if (!ids.add(entity.id)) same++;
        System.out.printf(
                "BENCH lists tiles=%d/%d entities=%d/%d missing=%d twice=%d foreign=%d sameId=%d%n",
                n, world.tileEntityList.size(), m, world.entities.size(), missing, twice, foreign, same);
    }

    /** Takes the picture once the next frame is complete. */
    private static void shoot(Minecraft minecraft) {
        wanted = SHOTS;
    }

    static void shoot() {
        wanted = true;
    }

    static String lastShot() {
        try {
            var file = (File) find(ScreenShot.class, "destFile").get(null);
            return file == null ? null : file.getName();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void resize(Minecraft minecraft) {
        int i = resized++;
        if (i % 12 == 11) minecraft.gameWindow.toggleFullscreen();
        else minecraft.gameWindow.setWindowSize(SIZES[i % SIZES.length][0], SIZES[i % SIZES.length][1]);
    }

    public static void drawn() {
        if (!wanted) return;
        wanted = false;
        Minecraft minecraft = Minecraft.getMinecraft();
        ScreenShot.saveScreenshot(
                minecraft,
                minecraft.getMinecraftDir(),
                minecraft.gameWindow.getWidthPixels(),
                minecraft.gameWindow.getHeightPixels());
    }

    /** Looking at every section takes long at a high distance, so it is not part of most frames. */
    private static final long LOOK = 50_000_000L;

    private static long looked;

    private static boolean settled(Minecraft minecraft, long now, String name) throws Exception {
        if (quiet == 0 && cursor == 0 && now - looked < LOOK) return false;
        int miss = quiet == 0 ? glance(minecraft) : missing(minecraft), all = total();
        if (miss < 0) return false;
        looked = now;
        // The parts are from different frames.
        if (miss == 0) miss = missing(minecraft);
        // After a teleport some sections count as finished until the renderer has moved them.
        if (miss > all / 2) half = 0;
        if (miss > all / 10) ninety = 0;
        if (half == 0 && miss <= all / 2) half = now - phase;
        if (ninety == 0 && miss <= all / 10) ninety = now - phase;
        int columns = loaded(minecraft);
        if (now >= sampleAt) {
            sampleAt = now + 1_000_000_000L;
            System.out.printf(
                    "BENCH progress %s t=%.1f loaded=%d missing=%d dirty=%d light=%d%n",
                    name,
                    (now - phase) / 1e9,
                    columns,
                    miss,
                    dirty(minecraft),
                    minecraft.currentWorld.getLightingEngine().pendingUpdates());
        }
        // Distant relights keep a few sections dirty. The world is filled when
        // every section has been meshed at least once and the light queue is empty.
        boolean done =
                miss == 0 && minecraft.currentWorld.getLightingEngine().pendingUpdates() == 0 && dirty(minecraft) < 32;
        if (!done) {
            quiet = 0;
            if (now - phase > LIMIT) {
                System.out.println("BENCH " + name + " TIMEOUT missing=" + miss);
                return true;
            }
            return false;
        }
        if (quiet++ == 0) {
            latest = now - phase;
            if (first == 0) {
                first = latest;
                frames(name + "-frames", now);
            }
        }
        if (quiet == 20 && PAIRS == 0) shoot(minecraft);
        if (quiet < 60) return false;
        System.out.printf(
                Locale.ROOT,
                "BENCH %s half=%.3f p90=%.3f full=%.3f settled=%.3f columns=%d sections=%d%n",
                name,
                half / 1e9,
                ninety / 1e9,
                first / 1e9,
                latest / 1e9,
                columns,
                all);
        return true;
    }

    private static void dump(Minecraft minecraft) throws Exception {
        var provider = minecraft.currentWorld.getChunkProvider();
        loaded(minecraft);
        var columns = new ArrayList<Chunk>();
        for (Object c : ((Map<?, ?>) loadedField.get(provider)).values()) columns.add((Chunk) c);
        try (var out = new DataOutputStream(new BufferedOutputStream(
                new GZIPOutputStream(new FileOutputStream(DUMP), 1 << 16) {
                    {
                        def.setLevel(1);
                    }
                },
                1 << 16))) {
            byte[] page = new byte[16384];
            int orphans = 0;
            for (var chunk : columns) {
                out.writeInt(chunk.pos.x);
                out.writeInt(chunk.pos.z);
                out.writeByte(chunk.isTerrainPopulated ? 1 : 0);
                for (int i = 0; i < 256; i++) out.writeShort(chunk.heightMap[i]);
                out.writeInt(chunk.tileEntityMap.size());
                for (var p : chunk.tileEntityMap.keySet()) if (!chunk.getBlock(p).isEntityTile) orphans++;
                for (int i = 0; i < 16; i++) {
                    var section = chunk.getSection(i);
                    Arrays.fill(page, (byte) 0);
                    for (int k = 0; k < 4096; k++) {
                        if (section.blocks != null) {
                            page[k] = (byte) (section.blocks[k] >> 8 & 63);
                            page[4096 + k] = (byte) section.blocks[k];
                        }
                        if (section.data != null && section.data.data != null) page[8192 + k] = section.data.data[k];
                        if (section.lightData != null) page[12288 + k] = section.lightData[k];
                    }
                    out.write(page);
                    out.write(section.lightData == null ? 0 : 1);
                }
            }
            if (orphans > 0) System.out.println("BENCH dumped orphans=" + orphans);
        }
        System.out.println("BENCH dumped columns=" + columns.size());
    }

    private static Screen inventory(Minecraft minecraft) throws Exception {
        var m = Minecraft.class.getDeclaredMethod("getInventoryScreen");
        m.setAccessible(true);
        return (Screen) m.invoke(minecraft);
    }

    private static void visit(Minecraft minecraft, int stop) throws Exception {
        GameSettings.SHOW_DEBUG_SCREEN.value = stop == 1;
        minecraft.displayScreen(
                switch (stop) {
                    case 2 -> new ScreenPause();
                    case 3 -> new ScreenOptions(null);
                    case 4 -> inventory(minecraft);
                    case 5 -> new ScreenChat();
                    case 6 -> new ScreenGuidebook(null);
                    case 7 -> new ScreenPhotoMode();
                    default -> null;
                });
    }

    /** Go to new terrain before each quit, and leave while it is still being prepared. */
    private static final boolean HURRY = Boolean.getBoolean("bench.hurry");
    /** Quit to the title and open the same world again this many times, comparing the blocks. */
    private static int reopens = Integer.getInteger("bench.reopen", 0);

    private static void leave(Minecraft minecraft) throws Exception {
        // The mod may be in the middle of a tick, which it finishes before it saves.
        try {
            Class.forName("dev.kxnar.bta.pacing.TickSlicer").getMethod("finish").invoke(null);
        } catch (ClassNotFoundException stock) {
        }
        int x = (int) Math.floor(px) >> 4, z = (int) Math.floor(pz) >> 4;
        var at = new TilePos();
        var columns = new ArrayList<Chunk>();
        for (int dz = -5; dz <= 5; dz++)
            for (int dx = -5; dx <= 5; dx++) {
                // Something to find again in every column.
                minecraft.currentWorld.setBlockTypeNotify(
                        at.set((x + dx) * 16 + dx + 7, 200 + reopens, (z + dz) * 16 + dz + 7), Blocks.BRICK_GOLD);
                columns.add(minecraft.currentWorld.getChunkFromChunkCoords(x + dx, z + dz));
            }
        minecraft.currentWorld.setBlockTypeNotify(
                at.set(x * 16 + 7, 210 + reopens, z * 16 + 7), Blocks.CHEST_PLANKS_OAK);
        ((TileEntityChest) minecraft.currentWorld.getTileEntity(at))
                .setItem(3, new ItemStack(Items.FOOD_APPLE, 2 + reopens));
        Reopen.leave(minecraft.currentWorld, columns);
        minecraft.displayScreen(new ScreenPause());
        var click = ScreenPause.class.getDeclaredMethod("buttonClicked", ButtonElement.class);
        click.setAccessible(true);
        long start = System.nanoTime();
        // The progress screen presents frames of its own.
        state = -2;
        click.invoke(minecraft.currentScreen, new ButtonElement(1, 0, 0, ""));
        System.out.printf(
                Locale.ROOT,
                "BENCH quit s=%.3f screen=%s%n",
                (System.nanoTime() - start) / 1e9,
                minecraft.currentScreen.getClass().getSimpleName());
        begin(8);
    }

    private static void enter(Minecraft minecraft) throws Exception {
        String name = OPEN.isEmpty() ? new File(minecraft.getMinecraftDir(), "saves").list()[0] : OPEN;
        long start = System.nanoTime();
        state = -2;
        minecraft.playerController = new PlayerControllerSP(minecraft);
        minecraft.startWorld(name);
        minecraft.displayScreen(null);
        System.out.printf(Locale.ROOT, "BENCH reopen s=%.3f%n", (System.nanoTime() - start) / 1e9);
        begin(9);
    }

    public static void frame() {
        if (Play.ON) {
            Play.frame();
            return;
        }
        Minecraft minecraft = Minecraft.getMinecraft();
        if (state < 0 || minecraft == null) return;
        try {
            step(minecraft);
            if (state > 0) Sampler.frame(state, n, last);
        } catch (Throwable thrown) {
            state = -1;
            thrown.printStackTrace();
            System.out.println("BENCH failed " + thrown);
            Runtime.getRuntime().halt(1);
        }
    }

    private static Method veil;
    private static long veiled;
    /** Whether the loading screen is still up while the mod draws the first frames. */
    private static boolean veiled() throws Exception {
        if (absentVeil) return false;
        try {
            if (veil == null)
                veil = Class.forName("dev.kxnar.bta.pacing.LoadingScreenHold").getMethod("down");
        } catch (ClassNotFoundException stock) {
            absentVeil = true;
            return false;
        }
        return (boolean) veil.invoke(null);
    }

    private static boolean absentVeil;

    private static void step(Minecraft minecraft) throws Exception {
        long now = System.nanoTime();
        // Nobody sees these frames. They count as opening the world.
        if (state == 1 && !filled && veiled >= 0) {
            if (veiled()) {
                if (veiled == 0) veiled = now;
                put(minecraft, px, py, pz, 0, 20);
                if (minecraft.currentWorld != null) minecraft.currentWorld.setWorldTime(TIME);
                return;
            }
            if (veiled > 0) {
                System.out.printf(Locale.ROOT, "BENCH veil s=%.3f%n", (now - veiled) / 1e9);
                begin(1);
                Parts.clear();
                veiled = -1;
                return;
            }
            veiled = -1;
        }
        if (state == 0) {
            if (!(minecraft.currentScreen instanceof ScreenMainMenu)) return;
            // Nobody opens a world in the first frame of the title screen.
            if (phase == 0) {
                phase = now;
                System.out.println("BENCH display " + minecraft.gameWindow.getWidthPixels() + "x"
                        + minecraft.gameWindow.getHeightPixels() + " renderer=" + OpenGLHelper.renderer);
                System.out.println(
                        "BENCH title ms=" + ManagementFactory.getRuntimeMXBean().getUptime());
                if (TEXTURES) Textures.print(minecraft);
            }
            if (TOUR && now - phase >= TITLE / 2 && n == 0) {
                n = 1;
                shoot(minecraft);
            }
            if (now - phase < TITLE) return;
            state = -2;
            // What choosing another texture pack does.
            if (Boolean.getBoolean("bench.reload")) minecraft.texturePackList.refresh();
            WorldConfiguration config = new WorldConfiguration();
            config.setWorldName("Bench");
            config.setGamemode(Gamemodes.CREATIVE);
            config.setNumericSeed(Long.getLong("bench.seed", 12345L));
            config.getSpawnerConfig().setHostileSpawning(false);
            if (!WORLD.isEmpty())
                config.setWorldTypeGroup(new WorldTypeGroups.Group(
                        (WorldType) WorldTypes.class.getField(WORLD).get(null)));
            begin(-2);
            if (OPEN.isEmpty()) minecraft.createAndStartWorld(config);
            else {
                minecraft.playerController = new PlayerControllerSP(minecraft);
                minecraft.startWorld(OPEN);
            }
            if (DIMENSION != 0) {
                minecraft.thePlayer.setPos(
                        minecraft.thePlayer.x + SHIFT * 8, minecraft.thePlayer.y, minecraft.thePlayer.z);
                minecraft.usePortal(DIMENSION, null);
            }
            minecraft.displayScreen(null);
            System.out.printf(Locale.ROOT, "BENCH open s=%.3f%n", (System.nanoTime() - phase) / 1e9);
            px = minecraft.thePlayer.x;
            pz = minecraft.thePlayer.z;
            py = Math.max(minecraft.thePlayer.y, minecraft.currentWorld.getHeightValue((int) Math.floor(px), (int)
                            Math.floor(pz)))
                    + 18;
            state = 1;
            last = System.nanoTime();
            n = 0;
            Parts.clear();
            Sampler.frame(state, 0, last);
            return;
        }
        Parts.frame(n);
        times[n++] = now - last;
        Sampler.frame(state, n, now);
        last = now;
        double t = (now - phase) / 1e9;
        if (minecraft.currentWorld != null) minecraft.currentWorld.setWorldTime(TIME);
        switch (state) {
            case 1 -> {
                put(minecraft, px, py, pz, t * 36 % 360, 20);
                // Java goes on compiling for a while, which whoever loads faster should not pay for.
                if ((filled || (filled = settled(minecraft, now, "fill"))) && now - phase >= WARM) {
                    if (KIT) kit(minecraft);
                    begin(TOUR ? 7 : PAIRS > 0 ? 6 : STILL > 0 ? 2 : FLY > 0 ? 3 : GLIDE > 0 ? 10 : JUMPS > 0 ? 4 : 5);
                }
            }
            case 2 -> {
                put(minecraft, px, py, pz, t * 360e9 / STILL, 20);
                if (RESIZE && t * 5 > resized) resize(minecraft);
                if (now - phase >= STILL / 3 && !settledDown) {
                    settledDown = true;
                    profile(1);
                }
                if (now - phase >= STILL) {
                    frames("still", now);
                    shoot(minecraft);
                    begin(FLY > 0 ? 3 : GLIDE > 0 ? 10 : JUMPS > 0 ? 4 : 5);
                }
            }
            case 3 -> {
                // Turning around every second unloads and reloads the same columns.
                double x = SWING ? SPEED * Math.abs((t + 1) % 2 - 1) : SPEED * t;
                put(minecraft, px + x, py + 12, pz, 270 + 20 * Math.sin(t), 18);
                int miss = glance(minecraft);
                if (miss >= 0) {
                    holes += miss / (double) total();
                    samples++;
                }
                if (now - phase >= FLY) {
                    frames("fly", now);
                    if (!SWING) px += SPEED * t;
                    begin(GLIDE > 0 ? 10 : JUMPS > 0 ? 4 : 5);
                    jump = 0;
                }
            }
            case 4 -> {
                if (n == 1) {
                    jump++;
                    px += 6000 + SHIFT;
                    pz += 4000;
                }
                put(minecraft, px, py + 12, pz, t * 36 % 360, 20);
                if (n < 8) return;
                if (settled(minecraft, now, "jump" + jump)) {
                    if (jump < JUMPS) begin(4);
                    else begin(5);
                }
            }
            case 10 -> {
                if (n == 1 && !settledDown2) put(minecraft, px, py + 12, pz, 270, 18);
                // Speeding up is not part of it.
                if (!settledDown2 && Glide.fly(minecraft, now - phase)) {
                    settledDown2 = true;
                    begin(10);
                    n = 0;
                    return;
                }
                if (!settledDown2) return;
                Glide.frame(minecraft, now, t);
                int miss = glance(minecraft);
                if (miss >= 0) {
                    holes += miss / (double) total();
                    samples++;
                }
                if (now - phase >= GLIDE) {
                    frames("glide", now);
                    Glide.report();
                    Glide.stop(minecraft);
                    px = minecraft.thePlayer.x;
                    py = minecraft.thePlayer.y - 12;
                    pz = minecraft.thePlayer.z;
                    begin(JUMPS > 0 ? 4 : 5);
                    jump = 0;
                }
            }
            case 6 -> {
                // The view takes a moment to stop bobbing.
                if (n == 1) {
                    quiet = 0;
                    half = now;
                }
                // Both pictures of a pair show the same moment.
                minecraft.timer.fps = quiet % 4 == 0 && now - half < 500_000_000L ? 1 : 0;
                minecraft.thePlayer.setNoclip(true);
                int i = quiet / 2;
                int view = i / 2 % 4;
                put(
                        minecraft,
                        px,
                        py + (view == 1 ? -16 : view == 3 ? 90 : 0),
                        pz,
                        i / 2 * 360. / PAIRS,
                        view == 0 ? 20 : view == 1 ? 5 : view == 2 ? -35 : 15);
                System.setProperty("btaopt.passes", String.valueOf(i % 2 == 1));
                long wait = quiet % 4 == 0 ? 1_200_000_000L : 300_000_000L;
                if (now - half >= wait) {
                    half = now;
                    if (quiet++ % 2 == 0) shoot(minecraft);
                }
                if (i == 2 * PAIRS) begin(5);
            }
            case 8 -> {
                if (now - phase > 300_000_000L) enter(minecraft);
            }
            case 9 -> {
                put(minecraft, px, py + 12, pz, 45, 20);
                if (settled(minecraft, now, "refill")) {
                    Reopen.compare(minecraft.currentWorld);
                    begin(5);
                }
            }
            case 7 -> {
                // One stop per 1.2 s. The picture is taken at the end of it.
                int stop = (int) (t / 1.2);
                put(minecraft, px, py, pz, 45, 20);
                minecraft.thePlayer.setNoclip(true);
                if (stop != jump - 100) {
                    jump = stop + 100;
                    half = now;
                    ninety = 0;
                    visit(minecraft, stop);
                }
                if (ninety == 0 && now - half > 900_000_000L) {
                    ninety = 1;
                    shoot(minecraft);
                }
                if (stop > 8) {
                    minecraft.displayScreen(null);
                    begin(5);
                }
            }
            case 5 -> {
                put(minecraft, px, py + 12, pz, 45, 20);
                if (n < 30) return;
                if (reopens > 0 && HURRY && !moved) {
                    moved = true;
                    px += 3000;
                    n = 0;
                    return;
                }
                if (reopens > 0 && HURRY) {
                    int cx = (int) Math.floor(px) >> 4, cz = (int) Math.floor(pz) >> 4;
                    for (int dz = -5; dz <= 5; dz++)
                        for (int dx = -5; dx <= 5; dx++)
                            if (!minecraft.currentWorld.isChunkLoaded(cx + dx, cz + dz)) return;
                    moved = false;
                }
                if (reopens > 0) {
                    reopens--;
                    leave(minecraft);
                    return;
                }
                state = -1;
                var rt = Runtime.getRuntime();
                if (SWING) lists(minecraft);
                System.out.printf(
                        "BENCH heap used=%d committed=%d%n",
                        (rt.totalMemory() - rt.freeMemory()) >> 20, rt.totalMemory() >> 20);
                if (!DUMP.isEmpty()) dump(minecraft);
                System.out.println("BENCH complete");
                minecraft.shutdown();
            }
            default -> {}
        }
    }
}
