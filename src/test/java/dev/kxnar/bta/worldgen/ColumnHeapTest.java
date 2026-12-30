package dev.kxnar.bta.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Verifies {@link ColumnHeap} ordering, in-place updates, lazy heapification and restoration. */
class ColumnHeapTest {
    @Test
    void ordersUpdatesAndRemovesFromAnyPosition() {
        var heap = new ColumnHeap(Column.EMPTY_HEAP);
        var random = new Random(19);
        var expected = new ArrayList<Column>();
        for (int i = 0; i < 600; i++) {
            var column = new Column(i, -i);
            long score = random.nextInt(200);
            heap.addOrUpdate(column, score);
            expected.add(column);
        }
        // Update scores in both directions (decrease-key and increase-key).
        for (int i = 0; i < 300; i++) {
            var column = expected.get(random.nextInt(expected.size()));
            heap.addOrUpdate(column, random.nextInt(400));
        }
        // Remove half from random positions.
        for (int i = 0; i < 300; i++) {
            var column = expected.remove(random.nextInt(expected.size()));
            assertTrue(heap.remove(column));
            assertFalse(heap.remove(column));
            assertEquals(Column.NO_HEAP, column.heapKind);
            assertEquals(-1, column.heapIndex);
        }
        assertDrainsInOrder(heap, expected);
    }

    @Test
    void lazyDirtyModeSupportsAdditionsRemovalsAndReheapify() {
        var heap = new ColumnHeap(Column.FINISHED_HEAP);
        var area = new LoadArea(true, 10, -5, 10, -5, 20, false, 0, 0);
        var expected = new ArrayList<Column>();

        heap.markDirty();
        assertTrue(heap.isDirty());
        for (int z = -8; z <= 8; z++) {
            for (int x = -8; x <= 8; x++) {
                var column = new Column(x, z);
                heap.addUnordered(column);
                expected.add(column);
            }
        }
        // Remove while dirty (O(1) swap-with-last path).
        var random = new Random(23);
        for (int i = 0; i < 80; i++) {
            var column = expected.remove(random.nextInt(expected.size()));
            assertTrue(heap.remove(column));
            assertFalse(heap.remove(column));
        }
        heap.ensureOrdered(area, 0);
        assertFalse(heap.isDirty());
        assertDrainsInOrder(heap, expected);
    }

    private static void assertDrainsInOrder(ColumnHeap heap, List<Column> expected) {
        assertEquals(expected.size(), heap.size());
        expected.sort(Comparator.comparingLong(c -> c.heapScore));
        for (var wanted : expected) {
            assertFalse(heap.isEmpty());
            var actual = heap.poll();
            assertEquals(wanted.heapScore, actual.heapScore);
            assertEquals(Column.NO_HEAP, actual.heapKind);
            assertEquals(-1, actual.heapIndex);
        }
        assertTrue(heap.isEmpty());
    }
}
