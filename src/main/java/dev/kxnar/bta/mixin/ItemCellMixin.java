package dev.kxnar.bta.mixin;

import dev.kxnar.bta.ItemGrid;
import net.minecraft.core.entity.EntityItem;
import org.spongepowered.asm.mixin.*;

@Mixin(
        value = {EntityItem.class, net.minecraft.core.entity.vehicle.EntityBoat.class},
        remap = false)
abstract class ItemCellMixin implements ItemGrid.Member {
    @Unique
    private ItemGrid opt$grid;

    @Unique
    private int opt$index, opt$depth;

    public boolean btaopt$attach(ItemGrid grid, int index) {
        if (opt$grid != null) return false;
        opt$grid = grid;
        opt$index = index;
        if (opt$depth != 0) grid.moving(index);
        else grid.locate(index, ((net.minecraft.core.entity.Entity) (Object) this).bb);
        return true;
    }

    public void btaopt$detach(ItemGrid grid) {
        if (opt$grid == grid) opt$grid = null;
    }

    public void btaopt$moving() {
        if (++opt$depth == 1 && opt$grid != null) opt$grid.moving(opt$index);
    }

    public void btaopt$moved() {
        if (--opt$depth == 0 && opt$grid != null)
            opt$grid.locate(opt$index, ((net.minecraft.core.entity.Entity) (Object) this).bb);
    }
}
