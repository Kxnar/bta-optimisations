package dev.kxnar.bta.mesh;

import net.minecraft.client.render.block.model.BlockModel;
import net.minecraft.core.block.Block;

public interface ModelLookup {
    BlockModel<?> btaopt$model(Block<?> block);
}
