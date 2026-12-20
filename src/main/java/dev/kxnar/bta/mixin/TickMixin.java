package dev.kxnar.bta.mixin;

import dev.kxnar.bta.StableCentre;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.List;
import net.minecraft.core.entity.player.Player;
import net.minecraft.core.util.helper.MathHelper;
import net.minecraft.core.world.World;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=World.class, remap=false)
abstract class TickMixin {
    @Shadow @Final public List<Player> players;
    @Unique private final StableCentre opt$centre = new StableCentre();
    @Unique private boolean opt$reuse;

    @Redirect(method="updateBlocksAndPlayCaveSounds", at=@At(value="INVOKE",
            target="Lit/unimi/dsi/fastutil/longs/LongOpenHashSet;clear()V"), allow=1)
    private void opt$begin(LongOpenHashSet positions) {
        if (players.getClass() == ObjectArrayList.class && players.size() == 1) {
            Player player = players.get(0);
            opt$reuse = opt$centre.reuse(MathHelper.floor(player.x / 16.0),
                    MathHelper.floor(player.z / 16.0), positions.size());
        } else {
            opt$centre.invalidate();
            opt$reuse = false;
        }
        if (!opt$reuse) positions.clear();
    }

    // Skip only the fill loop. The original iterator, loaded tests, LCG and all callbacks still run.
    @Redirect(method="updateBlocksAndPlayCaveSounds", at=@At(value="INVOKE",
            target="Ljava/util/List;size()I"), allow=1)
    private int opt$fillCount(List<?> list) {
        return opt$reuse ? 0 : list.size();
    }
}
