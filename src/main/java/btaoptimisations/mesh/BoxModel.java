package btaoptimisations.mesh;

import org.useless.dragonfly.data.block.mojang.CompiledBlockModelMojangData;

/** What {@code BoxModelMixin} adds to BTA's {@code StaticBlockModelMojang}, a block model made of boxes. */
public interface BoxModel {
    CompiledBlockModelMojangData btaopt$data();
}
