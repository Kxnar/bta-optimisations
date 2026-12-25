package bench;

import com.mojang.nbt.tags.CompoundTag;
import com.mojang.nbt.tags.ListTag;
import com.mojang.nbt.tags.Tag;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Map;
import java.util.Queue;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.concurrent.Semaphore;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ButtonElement;
import net.minecraft.client.gui.ScreenConnectFailed;
import net.minecraft.client.gui.ScreenConnecting;
import net.minecraft.client.gui.ScreenMainMenu;
import net.minecraft.client.gui.ScreenPause;
import net.minecraft.client.gui.container.ScreenContainerAbstract;
import net.minecraft.client.player.controller.PlayerControllerSP;
import net.minecraft.client.render.OpenGLHelper;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.entity.TileEntityChest;
import net.minecraft.core.entity.EntityItem;
import net.minecraft.core.item.Item;
import net.minecraft.core.item.ItemStack;
import net.minecraft.core.item.Items;
import net.minecraft.core.lang.I18n;
import net.minecraft.core.player.gamemode.Gamemodes;
import net.minecraft.core.util.helper.DamageType;
import net.minecraft.core.util.phys.HitResult;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.settings.WorldConfiguration;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * Plays with Better With Backpacks the way a person does. Keys and clicks enter
 * where the window system would deliver them, so all game code above that runs.
 * Every step prints what the player has, which must be the same in every client.
 */
public final class Play {
    /** Which script. "check" prints what an earlier game left in the save. */
    private static final String MODE = System.getProperty("bench.play", "");

    public static final boolean ON = !MODE.isEmpty();

    // ---- The keyboard and mouse.

    private static final Queue<long[]> KEYS = new ArrayDeque<>(), CLICKS = new ArrayDeque<>();
    private static final boolean[] down = new boolean[Keyboard.KEYBOARD_SIZE], buttons = new boolean[8];
    private static int cx, cy;

    public static void pollKeyboard(ByteBuffer to) {
        for (int i = 0; i < down.length; i++) to.put(i, (byte) (down[i] ? 1 : 0));
    }

    public static void readKeyboard(ByteBuffer to) {
        for (long[] e; to.remaining() >= 18 && (e = KEYS.poll()) != null; )
            to.putInt((int) e[0])
                    .put((byte) e[1])
                    .putInt(0)
                    .putLong(System.nanoTime())
                    .put((byte) 0);
    }

    public static void pollMouse(IntBuffer at, ByteBuffer to) {
        boolean held = Mouse.isGrabbed();
        at.put(0, held ? 0 : cx).put(1, held ? 0 : cy).put(2, 0);
        for (int i = 0; i < Math.min(buttons.length, to.capacity()); i++) to.put(i, (byte) (buttons[i] ? 1 : 0));
    }

    public static void readMouse(ByteBuffer to) {
        boolean held = Mouse.isGrabbed();
        for (long[] e; to.remaining() >= 22 && (e = CLICKS.poll()) != null; )
            to.put((byte) e[0])
                    .put((byte) e[1])
                    .putInt(held ? 0 : (int) e[2])
                    .putInt(held ? 0 : (int) e[3])
                    .putInt(0)
                    .putLong(System.nanoTime());
    }

    // ---- The script has its own thread, but only runs while the game waits in frame().

    private static final Semaphore script = new Semaphore(0), game = new Semaphore(0);
    private static boolean started, inside;
    private static volatile boolean over;
    private static int until, frames;
    private static Runnable task;
    private static Minecraft mc;

    static void frame() {
        if (over || inside) return;
        mc = Minecraft.getMinecraft();
        if (mc.currentWorld != null) mc.currentWorld.setWorldTime(6000);
        if (stay != null && mc.thePlayer != null) go(stay[0], stay[1], stay[2]);
        if (!started) {
            if (!(mc.currentScreen instanceof ScreenMainMenu)) return;
            started = true;
            System.out.println("BENCH display " + mc.gameWindow.getWidthPixels() + "x" + mc.gameWindow.getHeightPixels()
                    + " renderer=" + OpenGLHelper.renderer);
            var thread = new Thread(Play::run, "Player");
            thread.setDaemon(true);
            thread.start();
        } else {
            if (mc.ticksRan < until || frames-- > 0) return;
            if (task != null) {
                inside = true;
                try {
                    task.run();
                } finally {
                    inside = false;
                    task = null;
                }
            }
            script.release();
        }
        game.acquireUninterruptibly();
    }

    private static void run() {
        try {
            step(20);
            switch (MODE) {
                case "use" -> use(kit());
                case "travel" -> travel(kit());
                case "look" -> pictures(kit());
                case "server" -> server();
                case "check" -> check();
                default -> throw new IllegalArgumentException(MODE);
            }
            System.out.println("BENCH complete");
            main(mc::shutdown);
        } catch (Throwable thrown) {
            thrown.printStackTrace();
            System.out.println("BENCH failed " + thrown);
            Runtime.getRuntime().halt(1);
        }
        over = true;
        game.release();
    }

    private static void step(int ticks) {
        until = mc.ticksRan + ticks;
        frames = 2;
        game.release();
        script.acquireUninterruptibly();
    }

    private static void main(Runnable r) {
        task = r;
        step(1);
    }

    interface Test {
        boolean ok();
    }

    private static void await(String what, int ticks, Test test) {
        for (int end = mc.ticksRan + ticks; !test.ok(); step(1))
            if (mc.ticksRan > end) throw new IllegalStateException("No " + what + " on " + screen());
    }

    /** Where to hold the player in the air while columns come and go. */
    private static double[] stay;

    private static void go(double x, double y, double z) {
        var p = mc.thePlayer;
        p.fallDistance = 0;
        p.xd = p.yd = p.zd = 0;
        p.moveTo(x, y, z, p.yRot, p.xRot);
    }

    private static void home() {
        main(() -> go(x + .5, Y + 1.2, z + .5));
        step(10);
    }

    // ---- What a person can do.

    private static void press(int key) {
        set(key, true);
        step(1);
        set(key, false);
        step(2);
    }

    private static void set(int key, boolean on) {
        down[key] = on;
        KEYS.add(new long[] {key, on ? 1 : 0});
    }

    private static void button(int b, boolean on) {
        buttons[b] = on;
        CLICKS.add(new long[] {b, on ? 1 : 0, cx, cy});
        step(1);
    }

    private static void cursor(double x, double y) {
        var s = mc.currentScreen;
        int w = mc.resolution.getWidthScreenCoords(), h = mc.resolution.getHeightScreenCoords();
        cx = (int) ((x + .5) * w / s.width);
        cy = (int) ((s.height - .5 - y) * h / s.height);
        CLICKS.add(new long[] {-1, 0, cx, cy});
        step(1);
    }

    private static void over(int slot) {
        var s = (ScreenContainerAbstract) mc.currentScreen;
        var at = s.inventorySlots.slots.get(slot);
        cursor((s.width - s.xSize) / 2 + at.x + 8, (s.height - s.ySize) / 2 + at.y + 8);
    }

    private static void click(int slot, int b) {
        over(slot);
        button(b, true);
        button(b, false);
    }

    private static void shift(int slot) {
        over(slot);
        set(Keyboard.KEY_LSHIFT, true);
        step(1);
        button(0, true);
        button(0, false);
        set(Keyboard.KEY_LSHIFT, false);
        step(1);
    }

    private static void drag(int b, int... slots) {
        over(slots[0]);
        button(b, true);
        for (int i = 1; i < slots.length; i++) over(slots[i]);
        button(b, false);
    }

    private static void use(String type) {
        button(1, true);
        button(1, false);
        // BTA ignores some clicks right after a world has loaded, with and without other mods.
        for (int i = 0; i < 15 && !screen().equals(type); i++) step(1);
        if (!screen().equals(type)) {
            System.out.println("AGAIN " + type);
            button(1, true);
            button(1, false);
        }
        await(type, 40, () -> screen().equals(type));
    }

    private static void press(String label) {
        String text = I18n.getInstance().translateKey(label);
        for (Object object : mc.currentScreen.buttons)
            if (object instanceof ButtonElement b && text.equals(b.displayString)) {
                cursor(b.xPosition + 20, b.yPosition + 8);
                button(0, true);
                button(0, false);
                return;
            }
        throw new IllegalStateException("No button " + text + " on " + screen());
    }

    private static void look(double yaw, double pitch) {
        var p = mc.thePlayer;
        p.moveTo(p.x, p.y, p.z, (float) yaw, (float) pitch);
        step(3);
    }

    // ---- What there is to see.

    private static String screen() {
        return mc.currentScreen == null ? "none" : mc.currentScreen.getClass().getSimpleName();
    }

    private static int shots;

    private static void shot(String name) {
        // Later screenshots would show the names of earlier ones.
        main(mc.hudIngame::clearChatMessages);
        step(10);
        Bench.shoot();
        step(4);
        System.out.println("SHOT " + name + " " + Bench.lastShot());
    }

    static String text(Object tag) {
        if (tag instanceof CompoundTag c) {
            var sorted = new TreeMap<String, String>();
            for (var entry : ((Map<?, ?>) c.getValue()).entrySet())
                sorted.put(entry.getKey().toString(), text(entry.getValue()));
            return sorted.toString();
        }
        if (tag instanceof ListTag l) {
            var all = new ArrayList<String>();
            for (var t : l) all.add(text(t));
            return all.toString();
        }
        return String.valueOf(((Tag<?>) tag).getValue());
    }

    private static String text(ItemStack s) {
        if (s == null) return "-";
        String data = text(s.getData());
        return s.getItem().getKey().replaceAll(".*\\.(?=\\w+\\.\\w+$)", "") + "*" + s.stackSize + ":" + s.getMetadata()
                + (data.equals("{}") ? "" : data);
    }

    private static String text(ItemStack[] all) {
        var out = new StringJoiner(" ");
        for (int i = 0; i < all.length; i++) if (all[i] != null) out.add(i + "=" + text(all[i]));
        return out.toString();
    }

    private static void tell(String name) {
        var inventory = mc.thePlayer.inventory;
        var out = new StringBuilder(
                "PLAY " + name + " screen=" + screen() + " slot=" + inventory.getCurrentSlot() + " cursor="
                        + text(inventory.getHeldItemStack()) + " inventory=[" + text(inventory.mainInventory) + "]");
        if (mc.currentScreen instanceof ScreenContainerAbstract s) {
            var seen = new ItemStack[s.inventorySlots.slots.size() - 36];
            for (int i = 0; i < seen.length; i++)
                seen[i] = s.inventorySlots.slots.get(i).getItemStack();
            out.append(" open=[").append(text(seen)).append(']');
        }
        System.out.println(out);
    }

    private static Item find(String key) {
        for (Item i : Item.itemsList) if (i != null && i.getKey().endsWith(key)) return i;
        throw new IllegalStateException("No item " + key);
    }
    /** Index in the open menu of the player's slot. Zero to eight is the hotbar. */
    private static int mine(int slot) {
        int first = ((ScreenContainerAbstract) mc.currentScreen).inventorySlots.slots.size() - 36;
        return slot < 9 ? first + 27 + slot : first + slot - 9;
    }

    private static int where(String key) {
        var all = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < all.length; i++)
            if (all[i] != null && all[i].getItem().getKey().endsWith(key)) return i;
        throw new IllegalStateException("Lost " + key);
    }

    // ---- The game.

    private static int x, z;
    /** The floor, far above the ground. */
    private static int Y;

    private static void ready() {
        await("world", 1200, () -> mc.thePlayer != null && mc.currentWorld != null);
        step(20);
        await(
                "light",
                1200,
                () -> mc.currentWorld != null
                        && mc.currentWorld.getLightingEngine().pendingUpdates() == 0);
        // The first click only takes hold of the mouse.
        if (!mc.inGameHasFocus) {
            button(0, true);
            button(0, false);
        }
    }

    private static void reopen(String name) {
        long start = System.nanoTime();
        press(Keyboard.KEY_ESCAPE);
        await("pause", 40, () -> mc.currentScreen instanceof ScreenPause);
        press("gui.ingame_menu.button.save_and_quit");
        await("title", 600, () -> mc.currentScreen instanceof ScreenMainMenu);
        start("Play");
        System.out.printf("TIME %s %.3f%n", name, (System.nanoTime() - start) / 1e9);
        ready();
        tell(name);
    }

    private static void start(String name) {
        main(() -> {
            mc.playerController = new PlayerControllerSP(mc);
            mc.startWorld(name);
            mc.displayScreen(null);
        });
    }

    private static final double WORKBENCH = 270, CHEST = 90;

    private static void open(double yaw, String type) {
        look(yaw, 30);
        var hit = mc.objectMouseOver;
        System.out.println("AIM "
                + (hit instanceof HitResult.Tile t
                        ? mc.currentWorld.getBlockType(t.tilePos).getKey() + " at " + t.tilePos.x() + " "
                                + t.tilePos.y() + " " + t.tilePos.z() + " facing " + mc.thePlayer.yRot + " "
                                + mc.thePlayer.xRot + " bench=" + mc.currentWorld.getBlockId(x + 2, Y + 1, z)
                        : String.valueOf(hit))
                + " from " + mc.thePlayer.x + " " + mc.thePlayer.y + " " + mc.thePlayer.z + " focus="
                + mc.inGameHasFocus);
        use(type);
    }

    private static void close() {
        press(Keyboard.KEY_E);
        await("game", 40, () -> mc.currentScreen == null);
    }

    /** Eight of one thing around another. The rest of the stack goes back to where it was. */
    private static void craft(String around, String middle, String result) {
        open(WORKBENCH, "ScreenCrafting");
        int from = where(around);
        click(mine(from), 0);
        if (mc.thePlayer.inventory.getHeldItemStack().stackSize == 8) drag(1, 1, 2, 3, 6, 9, 8, 7, 4);
        else {
            for (int i : new int[] {1, 2, 3, 4, 6, 7, 8, 9}) click(i, 1);
            click(mine(from), 0);
        }
        click(mine(where(middle)), 0);
        click(5, 0);
        tell("grid " + result);
        shot("workbench-" + result);
        shift(0);
        tell("crafted " + result);
        // A number key moves what is under the cursor to that place in the hotbar.
        over(mine(where(result)));
        press(Keyboard.KEY_1);
        close();
        tell("in hand " + result);
    }

    private static void backpack(String type) {
        look(0, -35);
        press(Keyboard.KEY_1);
        use("GuiBackpack");
    }

    /** A new world with a floor in the sky, and things to work with. */
    private static ItemStack[] kit() {
        var named = new ItemStack(Items.TOOL_SWORD_DIAMOND, 1, 77);
        named.setCustomName("Keepsake");
        ItemStack[] kit = {
            new ItemStack(Items.LEATHER, 20),
            new ItemStack(Blocks.CHEST_PLANKS_OAK, 1),
            new ItemStack(Items.INGOT_IRON, 8),
            new ItemStack(Items.INGOT_GOLD, 8),
            new ItemStack(Items.DIAMOND, 8),
            new ItemStack(Blocks.STONE, 64),
            new ItemStack(Blocks.TORCH_COAL, 41),
            named,
            new ItemStack(Items.COAL, 33),
            new ItemStack(Blocks.GRASS, 5)
        };
        main(() -> {
            var config = new WorldConfiguration();
            config.setWorldName("Play");
            config.setGamemode(Gamemodes.SURVIVAL);
            config.setNumericSeed(12345);
            config.getSpawnerConfig().setHostileSpawning(false);
            config.getSpawnerConfig().setPassiveSpawning(false);
            mc.createAndStartWorld(config);
            mc.displayScreen(null);
        });
        ready();
        main(() -> {
            x = (int) Math.floor(mc.thePlayer.x);
            z = (int) Math.floor(mc.thePlayer.z);
            var w = mc.currentWorld;
            for (int i = -6; i <= 6; i++)
                for (int j = -6; j <= 6; j++) Y = Math.max(Y, w.getHeightValue(x + i, z + j) + 20);
            var at = new TilePos();
            for (int i = -6; i <= 6; i++)
                for (int j = -6; j <= 6; j++) w.setBlockTypeNotify(at.set(x + i, Y, z + j), Blocks.STONE);
            w.setBlockTypeNotify(at.set(x + 2, Y + 1, z), Blocks.WORKBENCH);
            w.setBlockTypeNotify(at.set(x - 2, Y + 1, z), Blocks.CHEST_PLANKS_OAK);
            mc.thePlayer.moveTo(x + .5, Y + 1.2, z + .5, 0, 0);
            var inventory = mc.thePlayer.inventory;
            for (int i = 0; i < kit.length; i++) inventory.setItem(9 + i, kit[i]);
        });
        step(30);
        tell("start");
        return kit;
    }

    private static EntityItem dropped() {
        EntityItem last = null;
        for (Object e : mc.currentWorld.entities)
            if (e instanceof EntityItem item && item.item.getItem().getKey().contains("backpack")) last = item;
        return last;
    }

    private static void fetch(EntityItem item) {
        main(() -> go(item.x, Y + 1.2, item.z));
        step(50);
        home();
    }

    private static void give(int slot, ItemStack item) {
        main(() -> mc.thePlayer.inventory.setItem(slot, item));
        step(2);
    }
    /** Every slot of the largest one, by hand. */
    private static void fill(ItemStack[] kit) {
        give(0, new ItemStack(find("backpack.diamond")));
        backpack("diamond");
        for (int round = 0; round < 3; round++) {
            for (int i = 0; i < 9; i++) {
                var s = kit[i].copy();
                if (s.getMaxStackSize() > 1) s.stackSize = 1 + (round * 9 + i) % s.getMaxStackSize();
                give(9 + i, s);
            }
            for (int i = 0; i < 9; i++) shift(mine(9 + i));
        }
        tell("filled");
        close();
    }

    /** Away from it, dead, and in another dimension. */
    private static void travel(ItemStack[] kit) {
        fill(kit);
        press(Keyboard.KEY_Q);
        step(25);
        give(0, mc.thePlayer.inventory.getItem(1));
        var away = dropped();
        main(() -> away.lifetime = -1);
        System.out.println("PLAY dropped " + text(away.item));
        main(() -> ((TileEntityChest) mc.currentWorld.getTileEntity(new TilePos().set(x - 2, Y + 1, z)))
                .setItem(5, away.item.copy()));

        // Far enough for BTA to forget the columns, and back.
        main(() -> stay = new double[] {x + 3000, 250, z});
        await("unloading", 1200, () -> !mc.currentWorld.isChunkLoaded(x >> 4, z >> 4));
        step(40);
        main(() -> stay = new double[] {x + .5, Y + 1.2, z + .5});
        await("loading", 1200, () -> mc.currentWorld.isChunkLoaded(x >> 4, z >> 4) && dropped() != null);
        ready();
        stay = null;
        step(20);
        System.out.println("PLAY returned " + (dropped() != away) + " " + text(dropped().item));
        open(CHEST, "ScreenContainer");
        tell("chest after return");
        close();
        fetch(dropped());
        tell("fetched");

        // Dying drops it, and the next life finds it.
        main(() -> mc.thePlayer.hurt(null, 1000, DamageType.GENERIC));
        await("death", 200, () -> screen().equals("ScreenGameOver"));
        step(30);
        press("gui.game_over.button.respawn");
        await("respawn", 400, () -> mc.currentScreen == null && mc.thePlayer.isAlive());
        main(() -> stay = new double[] {x + .5, Y + 1.2, z + 5.5});
        ready();
        stay = null;
        System.out.println("PLAY after death " + text(dropped().item));
        fetch(dropped());
        // Death throws the rest anywhere on the floor.
        for (Object e : mc.currentWorld.entities.toArray())
            if (e instanceof EntityItem item && !item.removed) fetch(item);
        tell("recovered");
        over:
        {
            int at = where("backpack.diamond");
            if (at == 0) break over;
            press(Keyboard.KEY_E);
            await("inventory", 40, () -> screen().equals("ScreenInventory"));
            main(() -> {});
            var s = ((ScreenContainerAbstract) mc.currentScreen).inventorySlots.slots;
            for (int i = 0; i < s.size(); i++)
                if (s.get(i).getItemStack() == mc.thePlayer.inventory.getItem(at)) {
                    over(i);
                    break;
                }
            press(Keyboard.KEY_1);
            close();
        }

        for (int dimension : new int[] {1, 0}) {
            main(() -> {
                mc.usePortal(dimension, null);
                mc.displayScreen(null);
                room();
            });
            ready();
            step(20);
            backpack("diamond");
            tell("dimension " + dimension);
            close();
        }
        reopen("travelled");
    }

    /** Beside the portal, which would otherwise take the player back. */
    private static void room() {
        var p = mc.thePlayer;
        int x = (int) Math.floor(p.x) + 8, y = (int) Math.floor(p.y), z = (int) Math.floor(p.z) + 8;
        var at = new TilePos();
        for (int i = -3; i <= 3; i++)
            for (int j = -1; j <= 4; j++)
                for (int k = -3; k <= 3; k++) {
                    boolean wall = Math.abs(i) == 3 || Math.abs(k) == 3 || j == -1 || j == 4;
                    mc.currentWorld.setBlockTypeNotify(at.set(x + i, y + j, z + k), wall ? Blocks.STONE : Blocks.AIR);
                }
        go(x + .5, y + .2, z + .5);
    }

    /** Everything that draws them. */
    private static void pictures(ItemStack[] kit) {
        fill(kit);
        String[] all = {"leather", "iron", "gold", "diamond"};
        for (int i = 0; i < 4; i++) give(1 + i, new ItemStack(find("backpack." + all[i])));
        main(() -> {
            for (int i = 0; i < 4; i++) {
                var item = new EntityItem(
                        mc.currentWorld, x - 1 + i * 1., Y + 1.2, z + 3.5, new ItemStack(find("backpack." + all[i])));
                item.xd = item.yd = item.zd = 0;
                item.bobOffset = 0;
                item.pickupDelay = 30000;
                mc.currentWorld.entityJoinedWorld(item);
            }
        });
        look(0, 30);
        step(20);
        shot("on-the-ground");
        look(0, -35);
        for (int i = 0; i < 4; i++) {
            press(Keyboard.KEY_2 + i);
            step(30);
            shot("held-" + all[i]);
        }
        press(Keyboard.KEY_1);
        // The guidebook on how to make them.
        for (int i = 0; i < 4; i++) {
            backpack("diamond");
            over(mine(1 + i));
            press(Keyboard.KEY_R);
            await("guidebook", 40, () -> screen().equals("ScreenGuidebook"));
            cursor(4, 4);
            shot("recipe-" + all[i]);
            // This goes back to the backpack.
            press(Keyboard.KEY_ESCAPE);
            if (mc.currentScreen != null) close();
        }
        // Other window sizes and another set of textures.
        backpack("diamond");
        cursor(4, 4);
        shot("before-reload");
        main(mc.texturePackList::refresh);
        step(20);
        shot("after-reload");
        tell("after reload");
        close();
        look(0, -35);
        shot("held-after-reload");
        press(Keyboard.KEY_F5);
        press(Keyboard.KEY_F5);
        look(0, 0);
        shot("front");
        press(Keyboard.KEY_F5);
    }

    private static void join() {
        main(() -> mc.displayScreen(new ScreenConnecting(mc, "127.0.0.1", Integer.getInteger("bench.port"))));
        await("server", 1200, () -> mc.currentWorld != null && mc.thePlayer != null);
        ready();
    }
    /**
     * With a server. Its console gives the things. Better With Backpacks 1.2.0-8.0 reads a slot which does not exist when
     * the contents change, and the server then disconnects the player, so this looks at what is left after that.
     */
    private static void server() {
        join();
        System.out.println("SERVER ready");
        await(
                "things",
                600,
                () -> mc.thePlayer.inventory.getItem(0) != null && mc.thePlayer.inventory.getItem(3) != null);
        step(20);
        tell("given");
        backpack("diamond");
        tell("empty");
        close();
        step(10);
        tell("closed");
        for (int i = 1; i <= 2; i++) {
            backpack("diamond");
            shift(mine(i));
            step(20);
            boolean out = mc.currentScreen instanceof ScreenConnectFailed;
            System.out.println("PLAY move " + i + (out ? " disconnected" : " accepted"));
            if (!out) {
                tell("moved " + i);
                close();
                press(Keyboard.KEY_ESCAPE);
                await("pause", 40, () -> mc.currentScreen instanceof ScreenPause);
                press("gui.ingame_menu.button.disconnect");
                await("title", 600, () -> mc.currentScreen instanceof ScreenMainMenu);
            }
            step(20);
            join();
            step(20);
            tell("joined again " + i);
            backpack("diamond");
            step(10);
            tell("inside " + i);
            close();
        }
    }

    private static void use(ItemStack[] kit) {

        // Make one, hold it, look at it.
        craft("item.leather", "chest.planks.oak", "backpack.leather");
        look(0, -35);
        shot("held-leather");
        press(Keyboard.KEY_F5);
        shot("held-behind");
        press(Keyboard.KEY_F5);
        shot("held-front");
        press(Keyboard.KEY_F5);

        // Every way of moving things.
        backpack("leather");
        tell("empty");
        shot("leather-empty");
        click(mine(14), 0);
        click(0, 0); // all of it
        tell("put stone");
        click(0, 1);
        click(4, 0); // half of it
        tell("half stone");
        shift(mine(15)); // torches
        shift(mine(16)); // named sword
        tell("shift");
        click(mine(17), 0);
        drag(0, 6, 7, 8); // coal over three slots
        tell("drag");
        over(6);
        press(Keyboard.KEY_5); // to the hotbar
        tell("number");
        click(7, 0);
        step(8);
        over(7);
        button(0, true);
        button(0, false);
        click(mine(18), 1);
        click(5, 0); // half the grass
        tell("grass");
        click(mine(0), 0); // the backpack itself, which closes it
        tell("itself");
        if (mc.currentScreen == null) backpack("leather");
        over(0);
        button(2, true);
        button(2, false); // sort
        tell("sort");
        over(2);
        shot("leather-full");
        cursor(4, 4);
        shot("leather-full-away");
        close();
        tell("closed");
        backpack("leather");
        tell("opened again");
        press(Keyboard.KEY_ESCAPE);
        await("game", 40, () -> mc.currentScreen == null);

        // Bigger ones keep what is inside.
        craft("ingot.iron", "backpack.leather", "backpack.iron");
        backpack("iron");
        tell("open iron");
        cursor(4, 4);
        shot("iron");
        close();
        craft("ingot.gold", "backpack.iron", "backpack.gold");
        backpack("gold");
        tell("open gold");
        cursor(4, 4);
        shot("gold");
        close();
        craft("item.diamond", "backpack.gold", "backpack.diamond");
        backpack("diamond");
        shift(mine(where("item.leather")));
        tell("open diamond");
        cursor(4, 4);
        shot("diamond");
        close();
        shot("held-diamond");

        // Throw it away and fetch it.
        look(0, 10);
        press(Keyboard.KEY_Q);
        step(25);
        var lost = dropped();
        System.out.println("PLAY dropped " + text(lost.item));
        look(0, 35);
        shot("dropped");
        step(20);
        fetch(lost);
        tell("picked up");

        // Leave the world with it in hand, then with it in a chest.
        reopen("reopened in hand");
        backpack("diamond");
        tell("reopened inside");
        cursor(4, 4);
        shot("reopened");
        close();
        open(CHEST, "ScreenContainer");
        shift(mine(0));
        tell("in chest");
        cursor(4, 4);
        shot("chest");
        close();
        reopen("reopened in chest");
        open(CHEST, "ScreenContainer");
        tell("chest again");
        shift(0);
        tell("out of chest");
        over(mine(where("backpack.diamond")));
        press(Keyboard.KEY_1);
        close();

        // Leave straight after a change, more than once.
        for (int i = 0; i < 3; i++) {
            backpack("diamond");
            click(i, 0);
            click(20 + i, 0);
            tell("quick " + i);
            press(Keyboard.KEY_E);
            reopen("quick reopened " + i);
        }
        // One stays in the chest, and the game ends with a backpack open.
        main(() -> ((TileEntityChest) mc.currentWorld.getTileEntity(new TilePos().set(x - 2, Y + 1, z)))
                .setItem(5, mc.thePlayer.inventory.getItem(0).copy()));
        backpack("diamond");
        click(20, 0);
        click(9, 0);
        shift(mine(where("grass")));
        tell("last");
    }

    /** In another process, and perhaps another client, than the one that wrote the save. */
    private static void check() {
        start(System.getProperty("bench.open"));
        ready();
        tell("checked");
        x = (int) Math.floor(mc.thePlayer.x);
        z = (int) Math.floor(mc.thePlayer.z);
        Y = (int) Math.floor(mc.thePlayer.y + .1) - 1;
        var chest = (TileEntityChest) mc.currentWorld.getTileEntity(new TilePos().set(x - 2, Y + 1, z));
        System.out.println("PLAY checked chest 5=" + text(chest.getItem(5)));
        backpack("diamond");
        tell("checked inside");
        cursor(4, 4);
        shot("checked");
        close();
    }
}
