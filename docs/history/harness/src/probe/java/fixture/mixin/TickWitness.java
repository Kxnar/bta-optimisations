package fixture.mixin;

import fixture.ScheduleTrial;
import fixture.TickAudit;
import java.util.Random;
import net.minecraft.core.block.Block;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = World.class, remap = false)
abstract class TickWitness {
    @Redirect(
            method = {
                "tickPendingTicks",
                "scheduleBlockUpdate(Lnet/minecraft/core/world/pos/TilePosc;Lnet/minecraft/core/block/Block;J)V"
            },
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/block/Block;updateTick(Lnet/minecraft/core/world/World;Lnet/minecraft/core/world/pos/TilePosc;Ljava/util/Random;Z)V"),
            require = 2,
            allow = 2)
    private void deadline(Block<?> block, World world, TilePosc pos, Random rng, boolean random) {
        ScheduleTrial.visit(block, world, pos, random);
        block.updateTick(world, pos, rng, random);
    }

    @Redirect(
            method = "updateBlocksAndPlayCaveSounds",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/core/block/Block;updateTick(Lnet/minecraft/core/world/World;Lnet/minecraft/core/world/pos/TilePosc;Ljava/util/Random;Z)V"),
            allow = 1)
    private void trace(Block<?> block, World world, TilePosc pos, Random rng, boolean random) {
        TickAudit.tick(block.id(), pos, random);
        block.updateTick(world, pos, rng, random);
    }
}
