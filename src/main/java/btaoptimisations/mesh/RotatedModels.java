package btaoptimisations.mesh;

import btaoptimisations.mesh.RotatedModel.Turn;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReferenceArray;
import org.useless.dragonfly.models.block.mojang.StaticBlockModelMojang;

/**
 * The {@link RotatedModel}s of one block model, each made when it is first needed. If two threads make the same one at
 * once, either will do.
 */
public final class RotatedModels {
    /** The {@link BlockFacts#modelVersion} that these belong to. */
    public final int version = BlockFacts.modelVersion();

    private final StaticBlockModelMojang source;
    /**
     * By {@code turnsX | turnsY << 2 | turnsZ << 4 | keepsTexture << 6}. Null if not made yet, and empty if BTA has to draw
     * it.
     */
    private final AtomicReferenceArray<Optional<RotatedModel>> models = new AtomicReferenceArray<>(1 << 7);

    public RotatedModels(StaticBlockModelMojang source) {
        this.source = source;
    }

    /** The parameters are those of {@code renderAttached}. Returns null if BTA has to draw this one. */
    public RotatedModel get(int turnsX, int turnsY, int turnsZ, boolean keepsTexture) {
        boolean isAnyOutOfRange = ((turnsX | turnsY | turnsZ) & ~3) != 0;
        if (isAnyOutOfRange) return null;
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
