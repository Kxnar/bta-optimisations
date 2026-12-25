package dev.kxnar.bta.mixin.entity;

import dev.kxnar.bta.entity.MovingEntityGrid;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.entity.EntityItem;
import net.minecraft.core.entity.vehicle.EntityBoat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Items and boats tell the {@link MovingEntityGrid} they are in when they move. */
@Mixin(
        value = {EntityItem.class, EntityBoat.class},
        remap = false)
abstract class EntityGridMemberMixin implements MovingEntityGrid.Member {
    @Unique
    private MovingEntityGrid opt$grid;

    @Unique
    private int opt$index, opt$depth;

    public boolean btaopt$attach(MovingEntityGrid grid, int index) {
        if (opt$grid != null) return false;
        opt$grid = grid;
        opt$index = index;
        if (opt$depth != 0) grid.moving(index);
        else grid.locate(index, ((Entity) (Object) this).bb);
        return true;
    }

    public void btaopt$detach(MovingEntityGrid grid) {
        if (opt$grid == grid) opt$grid = null;
    }

    public void btaopt$moving() {
        if (++opt$depth == 1 && opt$grid != null) opt$grid.moving(opt$index);
    }

    public void btaopt$moved() {
        if (--opt$depth == 0 && opt$grid != null) opt$grid.locate(opt$index, ((Entity) (Object) this).bb);
    }
}
