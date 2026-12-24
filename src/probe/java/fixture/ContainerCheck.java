package fixture;

import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.container.ScreenContainer;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.item.ItemStack;
import net.minecraft.core.item.Items;
import net.minecraft.core.player.inventory.container.ContainerSimple;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL41;

/** Compare complete RGBA frames of the real container before, during and after slot changes. */
final class ContainerCheck {
    static void run(Minecraft minecraft) throws Exception {
        var inventory = new ContainerSimple("gui.crafting.label.crafting", 27);
        inventory.setItem(0, new ItemStack(Blocks.STONE, 32));
        inventory.setItem(1, new ItemStack(Blocks.GLASS, 8));
        inventory.setItem(2, new ItemStack(Blocks.FENCE_PLANKS_OAK, 16));
        inventory.setItem(3, new ItemStack(Blocks.SLAB_COBBLE_STONE, 11));
        inventory.setItem(4, new ItemStack(Blocks.GLOWSTONE, 4));
        inventory.setItem(9, new ItemStack(Items.STICK, 13));
        inventory.setItem(10, new ItemStack(Items.DIAMOND, 2));
        inventory.setItem(11, new ItemStack(Items.INGOT_IRON, 48));
        inventory.setItem(12, new ItemStack(Items.TOOL_PICKAXE_IRON, 1, 37));
        int width = minecraft.gameWindow.getWidthPixels(), height = minecraft.gameWindow.getHeightPixels();
        var pixels = BufferUtils.createByteBuffer(width * height * 4);
        var hash = MessageDigest.getInstance("SHA-256");
        var screen = new ScreenContainer(minecraft.thePlayer.inventory, inventory);
        minecraft.displayScreen(screen);
        var views = new byte[3][];
        byte[] opening = new byte[width * height * 4];
        try {
            for (int i = 0; i < 3; i++) {
                inventory.setItem(10, new ItemStack(Items.DIAMOND, i == 1 ? 41 : 2));
                inventory.setItem(3, i == 1 ? null : new ItemStack(Blocks.SLAB_COBBLE_STONE, 11));
                inventory.setItem(26, i == 1 ? new ItemStack(Blocks.BASALT, 64) : null);
                for (int n = 0; n < 3; n++) Checks.settle(minecraft);
                if (minecraft.currentScreen != screen) throw new AssertionError("container closed");
                GL41.glReadPixels(0, 0, width, height, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, pixels.clear());
                if (i == 0) {
                    // Retain the original opening capture. Measure the live
                    // background separately from the exact restored frame.
                    pixels.get(0, opening);
                    for (int n = 0; n < 3; n++) Checks.settle(minecraft);
                    GL41.glReadPixels(0, 0, width, height, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, pixels.clear());
                    int changed = 0;
                    for (int j = 0; j < opening.length; j++) {
                        int delta = Math.abs((opening[j] & 255) - (pixels.get(j) & 255));
                        if (delta == 0) continue;
                        int x = j / 4 % width, y = j / 4 / width;
                        if (delta > 1
                                || (j & 3) == 3
                                || Math.abs(x - width / 2) < 166 && Math.abs(y - height / 2) < 140)
                            throw new AssertionError("unstable inventory at " + x + "," + y + " delta=" + delta);
                        changed++;
                    }
                    System.out.println("FIXTURE opening hash=" + HexFormat.of().formatHex(hash.digest(opening))
                            + " background channels changed by one=" + changed);
                }
                hash.update(pixels);
                views[i] = hash.digest();
                System.out.println("CHECK container-" + i + " " + HexFormat.of().formatHex(views[i]));
            }
        } finally {
            minecraft.displayScreen(null);
        }
        if (!Arrays.equals(views[0], views[2]) || Arrays.equals(views[0], views[1]))
            throw new AssertionError("container did not restore");
    }
}
