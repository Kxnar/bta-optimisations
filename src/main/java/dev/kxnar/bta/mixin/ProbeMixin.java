package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Neighbourhood;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.lighting.LightingEngineLegacy;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

abstract class ProbeMixin {
    @Mixin(value=World.class,remap=false)
    static abstract class Tick {
        @Redirect(method="updateBlocksAndPlayCaveSounds",at=@At(value="INVOKE",
                target="Lnet/minecraft/core/world/World;isChunkLoaded(II)Z"),allow=1)
        private boolean opt$tickResident(World world,int x,int z) {
            if (world.getClass()==WorldClient.class && world.getChunkProvider() instanceof Neighbourhood provider)
                return provider.btaopt$probe(x,z);
            return world.isChunkLoaded(x,z);
        }
    }

    @Mixin(value=LightingEngineLegacy.class,remap=false)
    static abstract class Light {
        @Redirect(method="scheduleLightingUpdate",at=@At(value="INVOKE",
                target="Lnet/minecraft/core/world/World;isBlockLoaded(III)Z"),allow=1)
        private boolean opt$centreLoaded(World world,int x,int y,int z) {
            if (world.getClass()==WorldClient.class && y==0 && x>=-32000000 && x<=32000000
                    && z>=-32000000 && z<=32000000 && world.getHeightBlocks()>0
                    && world.getChunkProvider() instanceof Neighbourhood provider)
                return provider.btaopt$probe(x>>4,z>>4);
            return world.isBlockLoaded(x,y,z);
        }
    }
}
