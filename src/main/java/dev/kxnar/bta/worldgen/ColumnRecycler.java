package dev.kxnar.bta.worldgen;

import dev.kxnar.bta.world.ChunkMemoryPool;
import dev.kxnar.bta.world.ChunkMemoryPool.RetiredColumn;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Columns that left the pipeline and wait until nobody can hold their memory any more. Then it goes to
 * the {@link ChunkMemoryPool}. The lock of the {@link ChunkPipeline} guards all of it.
 */
final class ColumnRecycler {
    /** How many entries to look at in one go, because others wait for the lock meanwhile. */
    private static final int LOOK_AT = 32;

    private final SaveBacklog saves;
    /** The one that left first comes first. */
    private final ArrayDeque<RetiredColumn> retired = new ArrayDeque<>();
    /** The save thread still read these when their turn came. */
    private final ArrayDeque<RetiredColumn> waitingForSave = new ArrayDeque<>();

    ColumnRecycler(SaveBacklog saves) {
        this.saves = saves;
    }

    void add(RetiredColumn column) {
        if (ChunkMemoryPool.enabled()) retired.add(column);
    }

    void clear() {
        retired.clear();
        waitingForSave.clear();
    }

    /** Removes up to {@code most} columns that nobody uses. See {@link ChunkMemoryPool#oldestActivity}. */
    List<RetiredColumn> takeUnused(long oldestActivity, int most) {
        var unused = new ArrayList<RetiredColumn>(most);
        for (int i = Math.min(waitingForSave.size(), LOOK_AT); i > 0 && unused.size() < most; i--) {
            var column = waitingForSave.poll();
            if (column.unreachable(oldestActivity) && saves.isSaved(column.x, column.z)) unused.add(column);
            else waitingForSave.add(column);
        }
        for (int i = 0; i < LOOK_AT && unused.size() < most; i++) {
            var column = retired.peek();
            if (column == null || !column.unreachable(oldestActivity)) break;
            retired.poll();
            if (saves.isSaved(column.x, column.z)) unused.add(column);
            // Counts as retired from now on, because the save thread has only just used it.
            else waitingForSave.add(new RetiredColumn(column));
        }
        return unused;
    }
}
