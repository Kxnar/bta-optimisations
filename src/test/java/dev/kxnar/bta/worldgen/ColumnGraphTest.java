package dev.kxnar.bta.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Checks the shortcuts for moving the view and finding runnable columns. */
class ColumnGraphTest {
    private final ColumnGraph graph = new ColumnGraph(new SaveBacklog());

    @Test
    void followingThePlayerCoversTheSameColumnsAsThreeFullSquares() {
        var expected = new HashSet<Long>();
        var random = new Random(42);
        int x = 0, z = 0;
        for (int i = 0; i < 80; i++) {
            if (i % 20 == 0) {
                graph.clear();
                expected.clear();
            }
            int step = i % 13 == 0 ? 500 : 1;
            x += step * (random.nextInt(3) - 1);
            z += step * (random.nextInt(3) - 1);
            int gridX = x + random.nextInt(5) - 2, gridZ = z + random.nextInt(5) - 2;
            int radius = i / 8 + 3;
            var area = new LoadArea(i % 11 != 0, x, z, gridX, gridZ, radius, true, x - 12, z + 8);
            graph.setArea(area);
            if (area.hasPlayer()) {
                addSquare(expected, x, z, radius);
                addSquare(expected, gridX, gridZ, radius);
            }
            addSquare(expected, area.centreX(), area.centreZ(), LoadArea.CENTRE_RADIUS);
            assertEquals(expected.size(), graph.size());
            for (long key : expected) assertNotNull(graph.get((int) (key >> 32), (int) key));
        }
    }

    private static void addSquare(Set<Long> expected, int x, int z, int radius) {
        int reach = radius + ChunkPipeline.TERRAIN_RING;
        for (int dx = -reach; dx <= reach; dx++)
            for (int dz = -reach; dz <= reach; dz++) expected.add(ColumnGraph.key(x + dx, z + dz));
    }

    @Test
    void candidateOrderSurvivesReservationsAndSwappingInTheLastColumn() {
        graph.setArea(new LoadArea(true, 0, 0, 0, 0, 3, false, 0, 0));
        Column first = graph.get(1, 0), last = graph.get(-1, 0);
        Column centre = graph.get(0, 0);
        graph.setStage(first, Column.DECORATED);
        graph.setStage(centre, Column.DECORATED);
        for (Column column : graph.all()) if (column != last) graph.setStage(column, Column.DECORATED);
        graph.setStage(last, Column.DECORATED);
        assertEquals(new ColumnGraph.Pick(centre, ColumnJob.SOLVE_LIGHT), graph.pickNearest());
        graph.setStage(centre, Column.LIT);
        assertSame(first, graph.pickNearest().column());
        first.busy = true;
        assertSame(last, graph.pickNearest().column());
        first.busy = false;
        graph.undoLightAround(first);
        assertSame(centre, graph.pickNearest().column());
    }

    @Test
    void removingAndReplacingANeighbourInvalidatesAndRestoresDecoration() {
        graph.setArea(new LoadArea(true, 0, 0, 0, 0, 3, false, 0, 0));
        Column centre = graph.get(0, 0);
        for (Column column : graph.all()) graph.setStage(column, Column.TERRAIN);
        var expected = new ColumnGraph.Pick(centre, ColumnJob.DECORATE);
        assertEquals(expected, graph.pickNearest());
        graph.remove(graph.get(1, 1));
        assertEquals(8, centre.neighboursWithTerrain);
        assertNotSame(centre, graph.pickNearest().column());
        graph.setStage(graph.ensure(1, 1), Column.TERRAIN);
        assertEquals(expected, graph.pickNearest());
    }

    @Test
    void distantWritesCanUnblockAnIsolatedColumnAndMustWaitForReaders() {
        graph.setArea(new LoadArea(true, 0, 0, 0, 0, 3, false, 0, 0));
        Column edge = graph.get(6, 0);
        for (Column column : graph.all()) graph.setStage(column, column == edge ? Column.TERRAIN : Column.LIT);
        assertNull(graph.pickNearest());
        edge.distantWrites = List.of(new DistantWrites(edge.x, edge.z, new int[0], List.of()));
        graph.undoLightAround(edge);
        edge.readers++;
        assertNull(graph.pickNearest());
        edge.readers--;
        assertEquals(new ColumnGraph.Pick(edge, ColumnJob.APPLY_DISTANT_WRITES), graph.pickNearest());
        edge.distantWrites = null;
        graph.undoLightAround(edge);
        assertNull(graph.pickNearest());
    }
}
