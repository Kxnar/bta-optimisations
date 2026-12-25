package btaoptimisations.worldgen;

import btaoptimisations.world.ChunkMemoryPool;
import btaoptimisations.world.ChunkMemoryPool.RetiredColumn;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Holds columns that have left the pipeline until nobody can be using their memory any more. Then it goes to the
 * {@link ChunkMemoryPool}. Hold the lock of the {@link ChunkPipeline} to use it.
 */
final class ColumnRecycler {
    /** Per call, because others wait for the lock meanwhile. */
    private static final int MAX_CHECKED = 32;

    private final SaveBacklog saves;
    /** The oldest is first. */
    private final ArrayDeque<RetiredColumn> retired = new ArrayDeque<>();
    /** These were still being saved when their turn came. */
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
        for (int i = Math.min(waitingForSave.size(), MAX_CHECKED); i > 0 && unused.size() < most; i--) {
            var column = waitingForSave.poll();
            if (column.isUnreachable(oldestActivity) && saves.isSaved(column.x, column.z)) unused.add(column);
            else waitingForSave.add(column);
        }
        for (int i = 0; i < MAX_CHECKED && unused.size() < most; i++) {
            var column = retired.peek();
            if (column == null || !column.isUnreachable(oldestActivity)) break;
            retired.poll();
            if (saves.isSaved(column.x, column.z)) unused.add(column);
            // It has only just been in use, so its time starts again.
            else waitingForSave.add(new RetiredColumn(column));
        }
        return unused;
    }
}
