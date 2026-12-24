package dev.kxnar.bta.mesh;

import dev.kxnar.bta.mesh.RotatedModel.Turn;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReferenceArray;
import org.useless.dragonfly.models.block.mojang.StaticBlockModelMojang;

/**
 * The {@link RotatedModel}s of one block model, each made when it is first needed. Two threads may make the same one at
 * the same time, which does no harm.
 */
public final class RotatedModels {
    /** The {@link BlockFacts#modelVersion} that these belong to. */
    public final int version = BlockFacts.modelVersion();

    private final StaticBlockModelMojang source;
    /** Two bits for the turns around each axis and one for keepsTexture. Empty if BTA has to draw it. */
    private final AtomicReferenceArray<Optional<RotatedModel>> models = new AtomicReferenceArray<>(1 << 7);

    public RotatedModels(StaticBlockModelMojang source) {
        this.source = source;
    }

    /** The parameters are those of {@code renderAttached}. Null if BTA has to draw this one. */
    public RotatedModel get(int turnsX, int turnsY, int turnsZ, boolean keepsTexture) {
        if (((turnsX | turnsY | turnsZ) & ~3) != 0) return null;
        int index = turnsX | turnsY << 2 | turnsZ << 4 | (keepsTexture ? 1 << 6 : 0);
        var known = models.get(index);
        if (known == null) {
            known = Optional.ofNullable(make(new Turn(turnsX, turnsY, turnsZ, keepsTexture)));
            models.set(index, known);
        }
        return known.orElse(null);
    }

    private RotatedModel make(Turn turn) {
        // A subclass from another mod may draw something else.
        return source.getClass() == StaticBlockModelMojang.class ? RotatedModel.of(source, turn) : null;
    }
}
