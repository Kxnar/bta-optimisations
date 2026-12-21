package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Veins;
import java.util.Random;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.World;
import net.minecraft.core.world.generate.chunk.perlin.overworld.ChunkDecoratorOverworld;
import net.minecraft.core.world.generate.feature.WorldFeatureOre;
import net.minecraft.core.world.pos.TilePosc;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=ChunkDecoratorOverworld.class,remap=false)
abstract class DecorationMixin {
    @Shadow @Final private World world;

    @Redirect(method="decorate",at=@At(value="NEW",ordinal=0,target="(J)Ljava/util/Random;"),allow=1)
    private Random opt$stream(long seed) {
        return world.getClass()==WorldClient.class && ((Object)this).getClass()==ChunkDecoratorOverworld.class
                && Runtime.getRuntime().availableProcessors()>=4 ? new Veins(seed):new Random(seed);
    }

    @Unique private static final String opt$place="Lnet/minecraft/core/world/generate/feature/WorldFeatureOre;place(Lnet/minecraft/core/world/World;Ljava/util/Random;Lnet/minecraft/core/world/pos/TilePosc;)Z";

    @Redirect(method="decorate",at=@At(value="INVOKE",ordinal=0,target=opt$place),allow=1)
    private boolean opt$dirt(WorldFeatureOre feature,World w,Random rng,TilePosc pos) {
        return rng instanceof Veins veins && veins.tryPlace(w,pos,Blocks.DIRT.id()) || feature.place(w,rng,pos);
    }

    @Redirect(method="decorate",at=@At(value="INVOKE",ordinal=1,target=opt$place),allow=1)
    private boolean opt$gravel(WorldFeatureOre feature,World w,Random rng,TilePosc pos) {
        return rng instanceof Veins veins && veins.tryPlace(w,pos,Blocks.GRAVEL.id()) || feature.place(w,rng,pos);
    }
}
