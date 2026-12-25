package bench;

import static bench.Bench.game;

import net.minecraft.core.block.Blocks;
import net.minecraft.core.entity.EntityItem;
import net.minecraft.core.entity.animal.MobPig;
import net.minecraft.core.item.ItemStack;
import net.minecraft.core.item.Items;
import net.minecraft.core.player.gamemode.Gamemodes;

/** Survival mode with a full hotbar, and items and pigs all around, so that every view has some of them. */
final class SurvivalKit {
    private SurvivalKit() {}

    static void give() {
        var worn = new ItemStack(Items.TOOL_PICKAXE_IRON);
        worn.setMetadata(60);
        var things = new ItemStack[] {
            new ItemStack(Blocks.ICE, 3),
            new ItemStack(Blocks.GLASS_TINTED, 7),
            new ItemStack(Blocks.TORCH_COAL, 64),
            new ItemStack(Items.TOOL_SWORD_DIAMOND),
            worn,
            new ItemStack(Blocks.GRASS, 12),
            new ItemStack(Items.FOOD_APPLE, 2)
        };
        game.thePlayer.setGamemode(Gamemodes.SURVIVAL);
        for (int i = 0; i < things.length; i++) game.thePlayer.inventory.setItem(i, things[i]);

        var world = game.currentWorld;
        for (int i = 0; i < 12; i++) {
            double angle = i * Math.PI / 6;
            double x = Camera.x - 5 * Math.sin(angle), z = Camera.z + 5 * Math.cos(angle);
            world.entityJoinedWorld(new EntityItem(world, x, Camera.y - 1.5, z, things[i % things.length].copy()));

            double pigX = Camera.x - 9 * Math.sin(angle + 0.2), pigZ = Camera.z + 9 * Math.cos(angle + 0.2);
            var pig = new MobPig(world);
            pig.moveTo(pigX, world.getHeightValue((int) Math.floor(pigX), (int) Math.floor(pigZ)), pigZ, 30 * i, 0);
            world.entityJoinedWorld(pig);
        }
    }
}
