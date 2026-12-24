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
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ButtonElement;
import net.minecraft.client.gui.ScreenConnectFailed;
import net.minecraft.client.gui.ScreenConnecting;
import net.minecraft.client.gui.ScreenMainMenu;
import net.minecraft.client.gui.ScreenPause;
import net.minecraft.client.gui.container.ScreenContainerAbstract;
import net.minecraft.client.player.controller.PlayerControllerSP;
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
 * Plays with Better With Backpacks the way a person does. Keys and clicks enter where the window system would deliver
 * them, so all game code above that runs. Every step prints what the player has, which must be the same in every client.
 * tools/play.py starts this and compares what was printed.
 */
public final class Play {
    // ---- The keyboard and mouse.

    /** What LWJGL 2 calls the left and the right mouse button, and the wheel. */
    private static final int LEFT = 0, RIGHT = 1, MIDDLE = 2;
    /** In place of a button if the mouse has only moved. */
    private static final int NO_BUTTON = -1;

    private record KeyEvent(int key, boolean isDown) {
        static final int BYTES = 18;
    }

    private record MouseEvent(int button, boolean isDown, int x, int y) {
        static final int BYTES = 22;
    }

    private static final Queue<KeyEvent> keyEvents = new ArrayDeque<>();
    private static final Queue<MouseEvent> mouseEvents = new ArrayDeque<>();
    private static final boolean[] pressedKeys = new boolean[Keyboard.KEYBOARD_SIZE], pressedButtons = new boolean[8];
    /** In pixels from the lower left corner of the window. */
    private static int cursorX, cursorY;

    public static void pollKeyboard(ByteBuffer to) {
        for (int key = 0; key < pressedKeys.length; key++) to.put(key, byteOf(pressedKeys[key]));
    }

    public static void pollMouse(IntBuffer position, ByteBuffer to) {
        // While the game holds the mouse, this is the movement and not the position.
        boolean isGrabbed = Mouse.isGrabbed();
        position.put(0, isGrabbed ? 0 : cursorX);
        position.put(1, isGrabbed ? 0 : cursorY);
        position.put(2, 0); // wheel
        for (int button = 0; button < Math.min(pressedButtons.length, to.capacity()); button++)
            to.put(button, byteOf(pressedButtons[button]));
    }

    /** Writes events in the format of LWJGL 2. */
    public static void readKeyboard(ByteBuffer to) {
        while (to.remaining() >= KeyEvent.BYTES && !keyEvents.isEmpty()) {
            var event = keyEvents.poll();
            to.putInt(event.key);
            to.put(byteOf(event.isDown));
            to.putInt(0); // character
            to.putLong(System.nanoTime());
            to.put((byte) 0); // whether the key repeats
        }
    }

    public static void readMouse(ByteBuffer to) {
        boolean isGrabbed = Mouse.isGrabbed();
        while (to.remaining() >= MouseEvent.BYTES && !mouseEvents.isEmpty()) {
            var event = mouseEvents.poll();
            to.put((byte) event.button);
            to.put(byteOf(event.isDown));
            to.putInt(isGrabbed ? 0 : event.x);
            to.putInt(isGrabbed ? 0 : event.y);
            to.putInt(0); // wheel
            to.putLong(System.nanoTime());
        }
    }

    private static byte byteOf(boolean isSet) {
        return (byte) (isSet ? 1 : 0);
    }

    // ---- The script has its own thread, but only runs while the game waits in frame().

    private static final Semaphore scriptsTurn = new Semaphore(0), gamesTurn = new Semaphore(0);
    private static boolean hasStarted, isInTask;
    private static volatile boolean isOver;
    /** The script goes on after this tick, and after so many more frames. */
    private static int lastTick, framesLeft;
    /** What the script wants to have done on the game thread, or null. */
    private static Runnable task;

    private static Minecraft mc;

    static void frame() {
        if (isOver || isInTask) return;
        mc = Minecraft.getMinecraft();
        if (mc.currentWorld != null) mc.currentWorld.setWorldTime(6000);
        if (heldAt != null && mc.thePlayer != null) teleport(heldAt[0], heldAt[1], heldAt[2]);
        if (!hasStarted) {
            if (!(mc.currentScreen instanceof ScreenMainMenu)) return;
            hasStarted = true;
            TitleScreen.printClient();
            var thread = new Thread(Play::run, "Player");
            thread.setDaemon(true);
            thread.start();
        } else {
            if (mc.ticksRan < lastTick || framesLeft-- > 0) return;
            if (task != null) {
                isInTask = true;
                try {
                    task.run();
                } finally {
                    isInTask = false;
                    task = null;
                }
            }
            scriptsTurn.release();
        }
        gamesTurn.acquireUninterruptibly();
    }

    private static void run() {
        try {
            step(20);
            switch (Options.SCRIPT) {
                case "use" -> use(startWithKit());
                case "travel" -> travel(startWithKit());
                case "look" -> pictures(startWithKit());
                case "server" -> server();
                case "check" -> check();
                default -> throw new IllegalArgumentException(Options.SCRIPT);
            }
            System.out.println("BENCH complete");
            onGameThread(mc::shutdown);
        } catch (Throwable thrown) {
            thrown.printStackTrace();
            System.out.println("BENCH failed " + thrown);
            Runtime.getRuntime().halt(1);
        }
        isOver = true;
        gamesTurn.release();
    }

    /** Lets the game run for this long. */
    private static void step(int ticks) {
        lastTick = mc.ticksRan + ticks;
        framesLeft = 2;
        gamesTurn.release();
        scriptsTurn.acquireUninterruptibly();
    }

    /** Everything that changes the world or the screen has to go through this. */
    private static void onGameThread(Runnable action) {
        task = action;
        step(1);
    }

    private static void await(String what, int mostTicks, BooleanSupplier condition) {
        int end = mc.ticksRan + mostTicks;
        while (!condition.getAsBoolean()) {
            if (mc.ticksRan > end) throw new IllegalStateException("No " + what + " on " + screen());
            step(1);
        }
    }

    /** Where to hold the player in the air while columns come and go. Null if not at all. */
    private static double[] heldAt;

    private static void teleport(double toX, double toY, double toZ) {
        var player = mc.thePlayer;
        player.fallDistance = 0;
        player.xd = player.yd = player.zd = 0;
        player.moveTo(toX, toY, toZ, player.yRot, player.xRot);
    }

    private static void goHome() {
        onGameThread(() -> teleport(homeX + .5, floorY + 1.2, homeZ + .5));
        step(10);
    }

    // ---- What a person can do.

    private static void press(int key) {
        setKey(key, true);
        step(1);
        setKey(key, false);
        step(2);
    }

    private static void setKey(int key, boolean isDown) {
        pressedKeys[key] = isDown;
        keyEvents.add(new KeyEvent(key, isDown));
    }

    private static void setButton(int button, boolean isDown) {
        pressedButtons[button] = isDown;
        mouseEvents.add(new MouseEvent(button, isDown, cursorX, cursorY));
        step(1);
    }

    private static void clickHere(int button) {
        setButton(button, true);
        setButton(button, false);
    }

    /** Coordinates of the interface, which start at the upper left and are larger than pixels. */
    private static void moveCursor(double guiX, double guiY) {
        var screen = mc.currentScreen;
        int width = mc.resolution.getWidthScreenCoords(), height = mc.resolution.getHeightScreenCoords();
        cursorX = (int) ((guiX + .5) * width / screen.width);
        cursorY = (int) ((screen.height - .5 - guiY) * height / screen.height);
        mouseEvents.add(new MouseEvent(NO_BUTTON, false, cursorX, cursorY));
        step(1);
    }

    /** To where it does not touch anything, for pictures. */
    private static void moveCursorAway() {
        moveCursor(4, 4);
    }

    /** Slots in this and the next methods are those of the open menu, see {@link #inMenu}. */
    private static void pointAt(int slot) {
        var menu = (ScreenContainerAbstract) mc.currentScreen;
        var place = menu.inventorySlots.slots.get(slot);
        moveCursor((menu.width - menu.xSize) / 2 + place.x + 8, (menu.height - menu.ySize) / 2 + place.y + 8);
    }

    private static void click(int slot, int button) {
        pointAt(slot);
        clickHere(button);
    }

    private static void shiftClick(int slot) {
        pointAt(slot);
        setKey(Keyboard.KEY_LSHIFT, true);
        step(1);
        clickHere(LEFT);
        setKey(Keyboard.KEY_LSHIFT, false);
        step(1);
    }

    private static void drag(int button, int... slots) {
        pointAt(slots[0]);
        setButton(button, true);
        for (int i = 1; i < slots.length; i++) pointAt(slots[i]);
        setButton(button, false);
    }

    /** Opens the menu of the block or item in front of the player. */
    private static void openMenu(String screenClass) {
        clickHere(RIGHT);
        // BTA ignores some clicks right after a world has loaded, with and without other mods.
        for (int i = 0; i < 15 && !screen().equals(screenClass); i++) step(1);
        if (!screen().equals(screenClass)) {
            System.out.println("AGAIN " + screenClass);
            clickHere(RIGHT);
        }
        await(screenClass, 40, () -> screen().equals(screenClass));
    }

    private static void pressButton(String translationKey) {
        String label = I18n.getInstance().translateKey(translationKey);
        for (Object element : mc.currentScreen.buttons)
            if (element instanceof ButtonElement button && label.equals(button.displayString)) {
                moveCursor(button.xPosition + 20, button.yPosition + 8);
                clickHere(LEFT);
                return;
            }
        throw new IllegalStateException("No button " + label + " on " + screen());
    }

    private static void look(double yaw, double pitch) {
        var player = mc.thePlayer;
        player.moveTo(player.x, player.y, player.z, (float) yaw, (float) pitch);
        step(3);
    }

    // ---- What there is to see.

    private static String screen() {
        return mc.currentScreen == null ? "none" : mc.currentScreen.getClass().getSimpleName();
    }

    private static void takePicture(String name) {
        // Later screenshots would show the names of earlier ones.
        onGameThread(mc.hudIngame::clearChatMessages);
        step(10);
        Pictures.take(file -> System.out.println("SHOT " + name + " " + file.getName()));
        step(4);
    }

    /** BTA's own text has no fixed order. */
    private static String text(Object tag) {
        if (tag instanceof CompoundTag compound) {
            var sorted = new TreeMap<String, String>();
            for (var entry : ((Map<?, ?>) compound.getValue()).entrySet())
                sorted.put(entry.getKey().toString(), text(entry.getValue()));
            return sorted.toString();
        }
        if (tag instanceof ListTag list) {
            var elements = new ArrayList<String>();
            for (var element : list) elements.add(text(element));
            return elements.toString();
        }
        return String.valueOf(((Tag<?>) tag).getValue());
    }

    /** Such as {@code block.stone*64:0}, and then its data if it has any. */
    private static String text(ItemStack stack) {
        if (stack == null) return "-";
        String data = text(stack.getData());
        String lastTwoWordsOfKey = stack.getItem().getKey().replaceAll(".*\\.(?=\\w+\\.\\w+$)", "");
        return lastTwoWordsOfKey + "*" + stack.stackSize + ":" + stack.getMetadata() + (data.equals("{}") ? "" : data);
    }

    private static String text(ItemStack[] slots) {
        var words = new StringJoiner(" ");
        for (int i = 0; i < slots.length; i++) if (slots[i] != null) words.add(i + "=" + text(slots[i]));
        return words.toString();
    }

    /** Prints everything that the player has and sees. This is what play.py compares. */
    private static void report(String name) {
        var inventory = mc.thePlayer.inventory;
        var line = new StringBuilder(
                "PLAY " + name + " screen=" + screen() + " slot=" + inventory.getCurrentSlot() + " cursor="
                        + text(inventory.getHeldItemStack()) + " inventory=[" + text(inventory.mainInventory) + "]");
        if (mc.currentScreen instanceof ScreenContainerAbstract menu) {
            var contents = new ItemStack[menu.inventorySlots.slots.size() - PLAYER_SLOTS];
            for (int i = 0; i < contents.length; i++)
                contents[i] = menu.inventorySlots.slots.get(i).getItemStack();
            line.append(" open=[").append(text(contents)).append(']');
        }
        System.out.println(line);
    }

    private static Item itemCalled(String key) {
        for (Item item : Item.itemsList) if (item != null && item.getKey().endsWith(key)) return item;
        throw new IllegalStateException("No item " + key);
    }
    /** How many slots the player has, which are the last ones in every menu. */
    private static final int PLAYER_SLOTS = 36;

    private static final int HOTBAR_SLOTS = 9;

    /** Where a slot of the player is in the open menu. The player counts the hotbar first, and menus have it last. */
    private static int inMenu(int slot) {
        int first = ((ScreenContainerAbstract) mc.currentScreen).inventorySlots.slots.size() - PLAYER_SLOTS;
        return slot < HOTBAR_SLOTS ? first + PLAYER_SLOTS - HOTBAR_SLOTS + slot : first + slot - HOTBAR_SLOTS;
    }

    /** Which slot of the player has this item. */
    private static int slotWith(String key) {
        var slots = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < slots.length; i++)
            if (slots[i] != null && slots[i].getItem().getKey().endsWith(key)) return i;
        throw new IllegalStateException("Lost " + key);
    }

    // ---- The game.

    /** The middle of the floor, which is far above the ground. */
    private static int homeX, homeZ, floorY;

    private static void awaitWorld() {
        await("world", 1200, () -> mc.thePlayer != null && mc.currentWorld != null);
        step(20);
        await(
                "light",
                1200,
                () -> mc.currentWorld != null
                        && mc.currentWorld.getLightingEngine().pendingUpdates() == 0);
        // The first click only takes hold of the mouse.
        if (!mc.inGameHasFocus) clickHere(LEFT);
    }

    private static void reopen(String name) {
        long start = System.nanoTime();
        press(Keyboard.KEY_ESCAPE);
        await("pause", 40, () -> mc.currentScreen instanceof ScreenPause);
        pressButton("gui.ingame_menu.button.save_and_quit");
        await("title", 600, () -> mc.currentScreen instanceof ScreenMainMenu);
        openWorld("Play");
        System.out.printf("TIME %s %.3f%n", name, (System.nanoTime() - start) / 1e9);
        awaitWorld();
        report(name);
    }

    private static void openWorld(String name) {
        onGameThread(() -> {
            mc.playerController = new PlayerControllerSP(mc);
            mc.startWorld(name);
            mc.displayScreen(null);
        });
    }

    /** Which way to look from home. */
    private static final double WORKBENCH = 270, CHEST = 90;

    private static void open(double yaw, String screenClass) {
        look(yaw, 30);
        var hit = mc.objectMouseOver;
        System.out.println("AIM "
                + (hit instanceof HitResult.Tile t
                        ? mc.currentWorld.getBlockType(t.tilePos).getKey() + " at " + t.tilePos.x() + " "
                                + t.tilePos.y() + " " + t.tilePos.z() + " facing " + mc.thePlayer.yRot + " "
                                + mc.thePlayer.xRot + " bench="
                                + mc.currentWorld.getBlockId(homeX + 2, floorY + 1, homeZ)
                        : String.valueOf(hit))
                + " from " + mc.thePlayer.x + " " + mc.thePlayer.y + " " + mc.thePlayer.z + " focus="
                + mc.inGameHasFocus);
        openMenu(screenClass);
    }

    private static void close() {
        press(Keyboard.KEY_E);
        await("game", 40, () -> mc.currentScreen == null);
    }

    /** Eight of one thing around another. The rest of the stack goes back to where it was. */
    private static void craft(String around, String middle, String result) {
        open(WORKBENCH, "ScreenCrafting");
        int from = slotWith(around);
        click(inMenu(from), LEFT);
        // Slot 0 is the result, 1 to 9 are the grid, and 5 is its middle.
        if (mc.thePlayer.inventory.getHeldItemStack().stackSize == 8) drag(RIGHT, 1, 2, 3, 6, 9, 8, 7, 4);
        else {
            for (int slot : new int[] {1, 2, 3, 4, 6, 7, 8, 9}) click(slot, RIGHT);
            click(inMenu(from), LEFT);
        }
        click(inMenu(slotWith(middle)), LEFT);
        click(5, LEFT);
        report("grid " + result);
        takePicture("workbench-" + result);
        shiftClick(0);
        report("crafted " + result);
        // A number key moves what is under the cursor to that place in the hotbar.
        pointAt(inMenu(slotWith(result)));
        press(Keyboard.KEY_1);
        close();
        report("in hand " + result);
    }

    /** Opens the backpack in the first place of the hotbar. */
    private static void openBackpack() {
        look(0, -35);
        press(Keyboard.KEY_1);
        openMenu("GuiBackpack");
    }

    /** A new world with a floor in the sky, and things to work with. */
    private static ItemStack[] startWithKit() {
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
        onGameThread(() -> {
            var config = new WorldConfiguration();
            config.setWorldName("Play");
            config.setGamemode(Gamemodes.SURVIVAL);
            config.setNumericSeed(12345);
            config.getSpawnerConfig().setHostileSpawning(false);
            config.getSpawnerConfig().setPassiveSpawning(false);
            mc.createAndStartWorld(config);
            mc.displayScreen(null);
        });
        awaitWorld();
        onGameThread(() -> {
            homeX = (int) Math.floor(mc.thePlayer.x);
            homeZ = (int) Math.floor(mc.thePlayer.z);
            var world = mc.currentWorld;
            for (int dx = -6; dx <= 6; dx++)
                for (int dz = -6; dz <= 6; dz++)
                    floorY = Math.max(floorY, world.getHeightValue(homeX + dx, homeZ + dz) + 20);
            var pos = new TilePos();
            for (int dx = -6; dx <= 6; dx++)
                for (int dz = -6; dz <= 6; dz++)
                    world.setBlockTypeNotify(pos.set(homeX + dx, floorY, homeZ + dz), Blocks.STONE);
            world.setBlockTypeNotify(pos.set(homeX + 2, floorY + 1, homeZ), Blocks.WORKBENCH);
            world.setBlockTypeNotify(pos.set(homeX - 2, floorY + 1, homeZ), Blocks.CHEST_PLANKS_OAK);
            mc.thePlayer.moveTo(homeX + .5, floorY + 1.2, homeZ + .5, 0, 0);
            var inventory = mc.thePlayer.inventory;
            for (int i = 0; i < kit.length; i++) inventory.setItem(9 + i, kit[i]);
        });
        step(30);
        report("start");
        return kit;
    }

    private static EntityItem droppedBackpack() {
        EntityItem last = null;
        for (Object entity : mc.currentWorld.entities)
            if (entity instanceof EntityItem item
                    && item.item.getItem().getKey().contains("backpack")) last = item;
        return last;
    }

    private static void fetch(EntityItem item) {
        onGameThread(() -> teleport(item.x, floorY + 1.2, item.z));
        step(50);
        goHome();
    }

    private static TileEntityChest chest() {
        return (TileEntityChest) mc.currentWorld.getTileEntity(new TilePos().set(homeX - 2, floorY + 1, homeZ));
    }

    private static void give(int slot, ItemStack item) {
        onGameThread(() -> mc.thePlayer.inventory.setItem(slot, item));
        step(2);
    }
    /** Puts something into every slot of the largest backpack, by hand. */
    private static void fillBackpack(ItemStack[] kit) {
        give(0, new ItemStack(itemCalled("backpack.diamond")));
        openBackpack();
        for (int round = 0; round < 3; round++) {
            for (int i = 0; i < 9; i++) {
                var stack = kit[i].copy();
                // Another amount for each, so that none can be mixed up.
                if (stack.getMaxStackSize() > 1) stack.stackSize = 1 + (round * 9 + i) % stack.getMaxStackSize();
                give(9 + i, stack);
            }
            for (int i = 0; i < 9; i++) shiftClick(inMenu(9 + i));
        }
        report("filled");
        close();
    }

    /** Away from it, dead, and in another dimension. */
    private static void travel(ItemStack[] kit) {
        fillBackpack(kit);
        press(Keyboard.KEY_Q);
        step(25);
        give(0, mc.thePlayer.inventory.getItem(1));
        var away = droppedBackpack();
        onGameThread(() -> away.lifetime = -1);
        System.out.println("PLAY dropped " + text(away.item));
        onGameThread(() -> chest().setItem(5, away.item.copy()));

        // Far enough for BTA to forget the columns, and back.
        onGameThread(() -> heldAt = new double[] {homeX + 3000, 250, homeZ});
        await("unloading", 1200, () -> !mc.currentWorld.isChunkLoaded(homeX >> 4, homeZ >> 4));
        step(40);
        onGameThread(() -> heldAt = new double[] {homeX + .5, floorY + 1.2, homeZ + .5});
        await(
                "loading",
                1200,
                () -> mc.currentWorld.isChunkLoaded(homeX >> 4, homeZ >> 4) && droppedBackpack() != null);
        awaitWorld();
        heldAt = null;
        step(20);
        System.out.println("PLAY returned " + (droppedBackpack() != away) + " " + text(droppedBackpack().item));
        open(CHEST, "ScreenContainer");
        report("chest after return");
        close();
        fetch(droppedBackpack());
        report("fetched");

        // Dying drops it, and the next life finds it.
        onGameThread(() -> mc.thePlayer.hurt(null, 1000, DamageType.GENERIC));
        await("death", 200, () -> screen().equals("ScreenGameOver"));
        step(30);
        pressButton("gui.game_over.button.respawn");
        await("respawn", 400, () -> mc.currentScreen == null && mc.thePlayer.isAlive());
        onGameThread(() -> heldAt = new double[] {homeX + .5, floorY + 1.2, homeZ + 5.5});
        awaitWorld();
        heldAt = null;
        System.out.println("PLAY after death " + text(droppedBackpack().item));
        fetch(droppedBackpack());
        // Death throws the rest anywhere on the floor.
        for (Object entity : mc.currentWorld.entities.toArray())
            if (entity instanceof EntityItem item && !item.removed) fetch(item);
        report("recovered");
        takeBackpackInHand();

        for (int dimension : new int[] {1, 0}) {
            onGameThread(() -> {
                mc.usePortal(dimension, null);
                mc.displayScreen(null);
                buildRoom();
            });
            awaitWorld();
            step(20);
            openBackpack();
            report("dimension " + dimension);
            close();
        }
        reopen("travelled");
    }

    /** Death may have put it anywhere in the inventory. */
    private static void takeBackpackInHand() {
        int slot = slotWith("backpack.diamond");
        if (slot == 0) return;
        press(Keyboard.KEY_E);
        await("inventory", 40, () -> screen().equals("ScreenInventory"));
        step(1);
        var slots = ((ScreenContainerAbstract) mc.currentScreen).inventorySlots.slots;
        for (int i = 0; i < slots.size(); i++)
            if (slots.get(i).getItemStack() == mc.thePlayer.inventory.getItem(slot)) {
                pointAt(i);
                break;
            }
        press(Keyboard.KEY_1);
        close();
    }

    /** Beside the portal, which would otherwise take the player back. */
    private static void buildRoom() {
        var player = mc.thePlayer;
        int middleX = (int) Math.floor(player.x) + 8, bottom = (int) Math.floor(player.y);
        int middleZ = (int) Math.floor(player.z) + 8;
        var pos = new TilePos();
        for (int dx = -3; dx <= 3; dx++)
            for (int dy = -1; dy <= 4; dy++)
                for (int dz = -3; dz <= 3; dz++) {
                    boolean isWall = Math.abs(dx) == 3 || Math.abs(dz) == 3 || dy == -1 || dy == 4;
                    mc.currentWorld.setBlockTypeNotify(
                            pos.set(middleX + dx, bottom + dy, middleZ + dz), isWall ? Blocks.STONE : Blocks.AIR);
                }
        teleport(middleX + .5, bottom + .2, middleZ + .5);
    }

    /** Everything that draws them. */
    private static void pictures(ItemStack[] kit) {
        fillBackpack(kit);
        String[] materials = {"leather", "iron", "gold", "diamond"};
        for (int i = 0; i < 4; i++) give(1 + i, new ItemStack(itemCalled("backpack." + materials[i])));
        onGameThread(() -> {
            for (int i = 0; i < 4; i++) {
                var item = new EntityItem(
                        mc.currentWorld,
                        homeX - 1 + i * 1.,
                        floorY + 1.2,
                        homeZ + 3.5,
                        new ItemStack(itemCalled("backpack." + materials[i])));
                item.xd = item.yd = item.zd = 0;
                item.bobOffset = 0;
                item.pickupDelay = 30000;
                mc.currentWorld.entityJoinedWorld(item);
            }
        });
        look(0, 30);
        step(20);
        takePicture("on-the-ground");
        look(0, -35);
        for (int i = 0; i < 4; i++) {
            press(Keyboard.KEY_2 + i);
            step(30);
            takePicture("held-" + materials[i]);
        }
        press(Keyboard.KEY_1);
        // The guidebook on how to make them.
        for (int i = 0; i < 4; i++) {
            openBackpack();
            pointAt(inMenu(1 + i));
            press(Keyboard.KEY_R);
            await("guidebook", 40, () -> screen().equals("ScreenGuidebook"));
            moveCursorAway();
            takePicture("recipe-" + materials[i]);
            // This goes back to the backpack.
            press(Keyboard.KEY_ESCAPE);
            if (mc.currentScreen != null) close();
        }
        // Other window sizes and another set of textures.
        openBackpack();
        moveCursorAway();
        takePicture("before-reload");
        onGameThread(mc.texturePackList::refresh);
        step(20);
        takePicture("after-reload");
        report("after reload");
        close();
        look(0, -35);
        takePicture("held-after-reload");
        press(Keyboard.KEY_F5);
        press(Keyboard.KEY_F5);
        look(0, 0);
        takePicture("front");
        press(Keyboard.KEY_F5);
    }

    private static void join() {
        onGameThread(() -> mc.displayScreen(new ScreenConnecting(mc, "127.0.0.1", Integer.getInteger("bench.port"))));
        await("server", 1200, () -> mc.currentWorld != null && mc.thePlayer != null);
        awaitWorld();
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
        report("given");
        openBackpack();
        report("empty");
        close();
        step(10);
        report("closed");
        for (int i = 1; i <= 2; i++) {
            openBackpack();
            shiftClick(inMenu(i));
            step(20);
            boolean isDisconnected = mc.currentScreen instanceof ScreenConnectFailed;
            System.out.println("PLAY move " + i + (isDisconnected ? " disconnected" : " accepted"));
            if (!isDisconnected) {
                report("moved " + i);
                close();
                press(Keyboard.KEY_ESCAPE);
                await("pause", 40, () -> mc.currentScreen instanceof ScreenPause);
                pressButton("gui.ingame_menu.button.disconnect");
                await("title", 600, () -> mc.currentScreen instanceof ScreenMainMenu);
            }
            step(20);
            join();
            step(20);
            report("joined again " + i);
            openBackpack();
            step(10);
            report("inside " + i);
            close();
        }
    }

    private static void use(ItemStack[] kit) {

        // Make one, hold it, look at it.
        craft("item.leather", "chest.planks.oak", "backpack.leather");
        look(0, -35);
        takePicture("held-leather");
        press(Keyboard.KEY_F5);
        takePicture("held-behind");
        press(Keyboard.KEY_F5);
        takePicture("held-front");
        press(Keyboard.KEY_F5);

        // Every way of moving things.
        openBackpack();
        report("empty");
        takePicture("leather-empty");
        click(inMenu(14), LEFT);
        click(0, LEFT); // all of it
        report("put stone");
        click(0, RIGHT);
        click(4, LEFT); // half of it
        report("half stone");
        shiftClick(inMenu(15)); // torches
        shiftClick(inMenu(16)); // named sword
        report("shift");
        click(inMenu(17), LEFT);
        drag(LEFT, 6, 7, 8); // coal over three slots
        report("drag");
        pointAt(6);
        press(Keyboard.KEY_5); // to the hotbar
        report("number");
        click(7, LEFT);
        step(8);
        click(7, LEFT);
        click(inMenu(18), RIGHT);
        click(5, LEFT); // half the grass
        report("grass");
        click(inMenu(0), LEFT); // the backpack itself, which closes it
        report("itself");
        if (mc.currentScreen == null) openBackpack();
        click(0, MIDDLE); // sorts
        report("sort");
        pointAt(2);
        takePicture("leather-full");
        moveCursorAway();
        takePicture("leather-full-away");
        close();
        report("closed");
        openBackpack();
        report("opened again");
        press(Keyboard.KEY_ESCAPE);
        await("game", 40, () -> mc.currentScreen == null);

        // Bigger ones keep what is inside.
        craft("ingot.iron", "backpack.leather", "backpack.iron");
        openBackpack();
        report("open iron");
        moveCursorAway();
        takePicture("iron");
        close();
        craft("ingot.gold", "backpack.iron", "backpack.gold");
        openBackpack();
        report("open gold");
        moveCursorAway();
        takePicture("gold");
        close();
        craft("item.diamond", "backpack.gold", "backpack.diamond");
        openBackpack();
        shiftClick(inMenu(slotWith("item.leather")));
        report("open diamond");
        moveCursorAway();
        takePicture("diamond");
        close();
        takePicture("held-diamond");

        // Throw it away and fetch it.
        look(0, 10);
        press(Keyboard.KEY_Q);
        step(25);
        var lost = droppedBackpack();
        System.out.println("PLAY dropped " + text(lost.item));
        look(0, 35);
        takePicture("dropped");
        step(20);
        fetch(lost);
        report("picked up");

        // Leave the world with it in hand, then with it in a chest.
        reopen("reopened in hand");
        openBackpack();
        report("reopened inside");
        moveCursorAway();
        takePicture("reopened");
        close();
        open(CHEST, "ScreenContainer");
        shiftClick(inMenu(0));
        report("in chest");
        moveCursorAway();
        takePicture("chest");
        close();
        reopen("reopened in chest");
        open(CHEST, "ScreenContainer");
        report("chest again");
        shiftClick(0);
        report("out of chest");
        pointAt(inMenu(slotWith("backpack.diamond")));
        press(Keyboard.KEY_1);
        close();

        // Leave straight after a change, more than once.
        for (int i = 0; i < 3; i++) {
            openBackpack();
            click(i, LEFT);
            click(20 + i, LEFT);
            report("quick " + i);
            press(Keyboard.KEY_E);
            reopen("quick reopened " + i);
        }
        // One stays in the chest, and the game ends with a backpack open.
        onGameThread(() -> chest().setItem(5, mc.thePlayer.inventory.getItem(0).copy()));
        openBackpack();
        click(20, LEFT);
        click(9, LEFT);
        shiftClick(inMenu(slotWith("grass")));
        report("last");
    }

    /** In another process, and perhaps another client, than the one that wrote the save. */
    private static void check() {
        openWorld(System.getProperty("bench.open"));
        awaitWorld();
        report("checked");
        homeX = (int) Math.floor(mc.thePlayer.x);
        homeZ = (int) Math.floor(mc.thePlayer.z);
        floorY = (int) Math.floor(mc.thePlayer.y + .1) - 1;
        System.out.println("PLAY checked chest 5=" + text(chest().getItem(5)));
        openBackpack();
        report("checked inside");
        moveCursorAway();
        takePicture("checked");
        close();
    }
}
