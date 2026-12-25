package btaoptimisations.mixin.world;

import net.minecraft.client.world.WorldClient;
import net.minecraft.client.world.WorldEmpty;
import net.minecraft.core.world.Dimension;
import net.minecraft.core.world.biome.Biome;
import net.minecraft.core.world.chunk.DisplayChunk;
import net.minecraft.core.world.type.WorldType;
import net.minecraft.core.world.type.WorldTypes;
import org.spongepowered.asm.mixin.Mixin;

/**
 * The world that single blocks are shown in, such as in the guidebook. When it is created, BTA tries 10,000 random
 * places in it for a spawn point. It is all air, so none is found, and the last resort gets chosen.
 */
@Mixin(value = WorldEmpty.class, remap = false)
abstract class PreviewWorldMixin extends WorldClient {
    private PreviewWorldMixin(WorldClient parent, Dimension dimension) {
        super(parent, dimension);
    }

    @Override
    protected void getInitialSpawnLocation(Biome startingBiome) {
        WorldType type = getWorldType();
        if (startingBiome == null
                && DisplayChunk.displayBlockId == 0
                && (type == WorldTypes.OVERWORLD_DEFAULT || type == WorldTypes.OVERWORLD_EXTENDED))
            getLevelData().getSpawnPos().set(0, getHeightValue(0, 0) - 1, 0);
        else super.getInitialSpawnLocation(startingBiome);
    }
}
