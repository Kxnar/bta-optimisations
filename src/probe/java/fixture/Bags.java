package fixture;

import com.sajmonoriginal.betterwithbags.block.*;
import com.sajmonoriginal.betterwithbags.item.*;
import net.minecraft.client.Minecraft;
import net.minecraft.core.enums.HumanArmorShape;
import net.minecraft.core.item.*;
import net.minecraft.core.world.pos.TilePos;

final class Bags {
    static void setup(Minecraft mc, int y, boolean reopen) {
        var p = mc.thePlayer;
        var w = mc.currentWorld;
        var pos = new TilePos(8, y, 11);
        if (!reopen) {
            ItemStack worn = new ItemStack(BackpackItems.BACKPACK_SMALL);
            ItemStack[] items = new ItemStack[((ItemBackpack)worn.getItem()).getCapacity()];
            items[0] = new ItemStack(Items.DIAMOND, 7);
            ItemBackpack.setBackpackContents(worn, items);
            p.setItemInArmorSlot(HumanArmorShape.CHEST, worn);
            w.setBlockWithNotify(8, y, 11, BackpackBlocks.BACKPACK_BLOCK_MEDIUM.id());
            var bag = (TileEntityBackpack)w.getTileEntity(pos);
            bag.setTier(BackpackTier.MEDIUM);
            bag.setItem(2, new ItemStack(Items.DIAMOND, 17));
            bag.setAttachment(new ItemStack(BackpackItems.BEDROLL));
        }
        var bag = (TileEntityBackpack)w.getTileEntity(pos);
        var worn = ItemBackpack.getWornBackpackStack(p);
        var contents = ItemBackpack.getBackpackContents(worn);
        if (bag.getTier() != BackpackTier.MEDIUM || bag.getItem(2).getItem() != Items.DIAMOND
                || bag.getItem(2).stackSize != 17 || bag.getAttachment().getItem() != BackpackItems.BEDROLL
                || worn.getItem() != BackpackItems.BACKPACK_SMALL || contents[0].getItem() != Items.DIAMOND
                || contents[0].stackSize != 7) throw new AssertionError("Backpack mismatch");
        System.out.println("FIXTURE bags verified reopen=" + reopen);
    }
}
