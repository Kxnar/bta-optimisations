package dev.kxnar.bta.mixin;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.*;
import net.minecraft.client.render.terrain.*;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.world.World;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=ChunkRendererMultiDraw.class,remap=false)
abstract class EmptyTilesMixin extends ChunkRenderer {
    @Unique private static final boolean opt$auditTiles=Boolean.getBoolean("btaopt.audit");

    private EmptyTilesMixin(World w,List<TileEntity> tiles,int x,int y,int z,int size) {
        super(w,tiles,x,y,z,size);
    }

    // The local differences only remove elements. Never expose the empty
    // sentinel to an arbitrary destination or substitute a nonempty snapshot.
    @Unique private static final HashSet<TileEntity> opt$emptyTiles = new HashSet<>();
    @Unique private static int opt$skips;
    @Redirect(method="rebuild", at=@At(value="NEW",target="java/util/HashSet"),require=2,allow=2)
    private HashSet<TileEntity> opt$snapshot(Collection<TileEntity> values) {
        if (((Object)this).getClass()==ChunkRendererMultiDraw.class && values.getClass()==ArrayList.class
                && values.isEmpty() && globalRenderableBlockEntities.getClass()==ObjectArrayList.class) {
            if (opt$auditTiles && ++opt$skips==1000) System.out.println("AUDIT empty tile sets=1000");
            return opt$emptyTiles;
        }
        return new HashSet<>(values);
    }
}
