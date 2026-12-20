package fixture.mixin;

import fixture.TickAudit;
import java.util.Random;
import net.minecraft.core.block.Block;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=World.class, remap=false)
abstract class TickWitness {
    @Redirect(method="updateBlocksAndPlayCaveSounds", at=@At(value="INVOKE", target=
        "Lnet/minecraft/core/block/Block;updateTick(Lnet/minecraft/core/world/World;Lnet/minecraft/core/world/pos/TilePosc;Ljava/util/Random;Z)V"), allow=1)
    private void trace(Block<?> block, World world, TilePosc pos, Random rng, boolean random) {
        TickAudit.tick(block.id(), pos, random);
        block.updateTick(world, pos, rng, random);
    }
}
