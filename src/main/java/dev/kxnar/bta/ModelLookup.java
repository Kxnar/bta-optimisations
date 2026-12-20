package dev.kxnar.bta;

import net.minecraft.core.block.Block;
import net.minecraft.client.render.block.model.BlockModel;

public interface ModelLookup {
    BlockModel<?> btaopt$model(Block<?> block);
}
