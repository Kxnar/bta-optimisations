package bench;

import static bench.Bench.game;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.ButtonElement;
import net.minecraft.client.gui.ScreenPause;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.entity.TileEntityChest;
import net.minecraft.core.item.ItemStack;
import net.minecraft.core.item.Items;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.TilePos;

/** Changes something in every column nearby, and leaves through the button in the pause menu. */
final class LeavingWorld extends Step {
    private static final int QUIT_BUTTON = 1;

    /** A different number each time. */
    private final int round;

    LeavingWorld(int round) {
        this.round = round;
    }

    @Override
    void begin() throws Exception {
        finishTick();
        Reopen.leave(game.currentWorld, changeColumns());
        game.displayScreen(new ScreenPause());
        var click = ScreenPause.class.getDeclaredMethod("buttonClicked", ButtonElement.class);
        click.setAccessible(true);
        long start = System.nanoTime();
        click.invoke(game.currentScreen, new ButtonElement(QUIT_BUTTON, 0, 0, ""));
        System.out.printf(
                Locale.ROOT,
                "BENCH quit s=%.3f screen=%s%n",
                (System.nanoTime() - start) / 1e9,
                game.currentScreen.getClass().getSimpleName());
    }

    /** Our mod may be in the middle of a tick, and would finish it before it saves. The copies must be from after. */
    private static void finishTick() throws ReflectiveOperationException {
        try {
            Class.forName("btaoptimisations.pacing.TickSlicer")
                    .getMethod("finish")
                    .invoke(null);
        } catch (ClassNotFoundException notOurMod) {
            // BTA runs its ticks at once.
        }
    }

    private List<Chunk> changeColumns() {
        var world = game.currentWorld;
        int columnX = (int) Math.floor(Camera.x) >> 4, columnZ = (int) Math.floor(Camera.z) >> 4;
        var pos = new TilePos();
        var columns = new ArrayList<Chunk>();
        for (int dz = -5; dz <= 5; dz++)
            for (int dx = -5; dx <= 5; dx++) {
                pos.set((columnX + dx) * 16 + dx + 7, 200 + round, (columnZ + dz) * 16 + dz + 7);
                world.setBlockTypeNotify(pos, Blocks.BRICK_GOLD);
                columns.add(world.getChunkFromChunkCoords(columnX + dx, columnZ + dz));
            }
        pos.set(columnX * 16 + 7, 210 + round, columnZ * 16 + 7);
        world.setBlockTypeNotify(pos, Blocks.CHEST_PLANKS_OAK);
        ((TileEntityChest) world.getTileEntity(pos)).setItem(3, new ItemStack(Items.FOOD_APPLE, 2 + round));
        return columns;
    }

    @Override
    boolean frame(long now, double seconds) {
        return seconds > 0.3;
    }
}
