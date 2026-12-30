package dev.kxnar.bta.worldgen;

import static dev.kxnar.bta.worldgen.Column.DECORATED;
import static dev.kxnar.bta.worldgen.Column.EMPTY;
import static dev.kxnar.bta.worldgen.Column.LIT;
import static dev.kxnar.bta.worldgen.Column.LIVE;
import static dev.kxnar.bta.worldgen.Column.TERRAIN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Verifies {@link ColumnGraph} scheduling and incremental area coverage against brute-force oracles. */
class ColumnSchedulingTest {
    @Test
    void ensureAreaMatchesFullEnsureSquareAcrossWalksAndTeleports() {
        var graph = new ColumnGraph(new SaveBacklog());
        var reference = new ColumnGraph(new SaveBacklog());
        var random = new Random(0x5eed);

        int px = 0, pz = 0, gx = 0, gz = 0, cx = 0, cz = 0;
        for (int step = 0; step < 60; step++) {
            boolean teleport = step % 15 == 7;
            if (teleport) {
                px += random.nextInt(80) - 40;
                pz += random.nextInt(80) - 40;
                gx = px + random.nextInt(3) - 1;
                gz = pz + random.nextInt(3) - 1;
            } else {
                if (random.nextBoolean()) px += random.nextInt(3) - 1;
                if (random.nextBoolean()) pz += random.nextInt(3) - 1;
                gx = px + random.nextInt(3) - 1;
                gz = pz + random.nextInt(3) - 1;
            }
            if (step % 5 == 0) {
                cx = px + random.nextInt(5) - 2;
                cz = pz + random.nextInt(5) - 2;
            }
            int radius = 4 + (step % 3);
            boolean hasCentre = step % 4 != 0;
            var next = new LoadArea(true, px, pz, gx, gz, radius, hasCentre, cx, cz);

            graph.setArea(next);

            reference.ensureSquare(next.playerX(), next.playerZ(), next.radius() + ChunkPipeline.TERRAIN_RING);
            if (next.gridX() != next.playerX() || next.gridZ() != next.playerZ())
                reference.ensureSquare(next.gridX(), next.gridZ(), next.radius() + ChunkPipeline.TERRAIN_RING);
            if (next.hasCentre())
                reference.ensureSquare(
                        next.centreX(), next.centreZ(), LoadArea.CENTRE_RADIUS + ChunkPipeline.TERRAIN_RING);

            assertEquals(coordsOf(reference), coordsOf(graph), "mismatch at step " + step);

            // Prune far columns identically on both graphs (matching ChunkPipeline.tooFar).
            int limit = next.limit() + ChunkPipeline.TERRAIN_RING + 5;
            pruneFar(graph, next, limit);
            pruneFar(reference, next, limit);
            assertEquals(coordsOf(reference), coordsOf(graph), "mismatch after prune at step " + step);
        }
    }

    @Test
    void picksAndFinishesAlwaysMatchExactMinimumScoreOracle() {
        var saves = new SaveBacklog();
        var graph = new ColumnGraph(saves);
        var random = new Random(0xbeef);
        var running = new ArrayList<ColumnGraph.Pick>();

        int px = 0, pz = 0;
        for (int phase = 0; phase < 12; phase++) {
            boolean teleport = phase == 6;
            px += teleport ? 20 : 1;
            pz += teleport ? -15 : (phase % 2);
            var next = new LoadArea(true, px, pz, px - 1, pz, 3, true, px, pz);
            graph.setArea(next);

            for (int op = 0; op < 120; op++) {
                // Inject distant writes and busy/retire transitions to exercise changes in eligibility.
                if (op % 19 == 0) {
                    var target = graph.get(px + random.nextInt(5) - 2, pz + random.nextInt(5) - 2);
                    if (target != null && target.stage > EMPTY && target.stage < LIVE && !target.busy) {
                        if (target.distantWrites == null) target.distantWrites = new ArrayList<>();
                        target.distantWrites.add(new DistantWrites(target.x, target.z, new int[0], List.of()));
                        graph.undoLightAround(target);
                    }
                }

                // Compare pickNearest() against brute-force minimum score across all columns.
                long expectedPickScore = oracleBestPickScore(graph, next, saves);
                var pick = graph.pickNearest();
                if (expectedPickScore == Long.MAX_VALUE) {
                    assertNull(pick, "picked a job when oracle found none");
                } else {
                    assertNotNull(pick, "missed a startable job");
                    long actualScore = next.score(pick.column().x, pick.column().z, pick.job().ring);
                    assertEquals(expectedPickScore, actualScore, "picked non-minimal score job");
                    graph.reserve(pick.column(), pick.job());
                    running.add(pick);
                }

                // Finish one running job when several are in flight (or nothing more can start).
                if (running.size() >= 4 || (pick == null && !running.isEmpty())) {
                    var done = running.remove(random.nextInt(running.size()));
                    finishJob(graph, done);
                }

                // Compare takeNearestFinished() against brute-force minimum score across all LIT columns.
                if (op % 3 == 0) {
                    long expectedLitScore = oracleBestFinishedScore(graph, next);
                    if (expectedLitScore != Long.MAX_VALUE) {
                        assertFalse(graph.noneFinished(), "noneFinished was true while a wanted LIT column existed");
                    }
                    var taken = graph.takeNearestFinished();
                    if (expectedLitScore == Long.MAX_VALUE) {
                        assertNull(taken);
                    } else {
                        assertNotNull(taken);
                        assertEquals(LIVE, taken.stage);
                        assertEquals(expectedLitScore, next.score(taken.x, taken.z, 0));
                    }
                }

                assertCountsMatch(graph);
            }

            // Finish remaining in-flight jobs before pruning.
            while (!running.isEmpty()) finishJob(graph, running.remove(running.size() - 1));
            int limit = next.limit() + ChunkPipeline.TERRAIN_RING + 5;
            pruneFar(graph, next, limit);
            assertCountsMatch(graph);
        }

        // Verify retiring a LIVE column and releasing it makes it eligible for SOLVE_LIGHT again.
        var live = graph.get(px, pz);
        assertNotNull(live);
        if (live.stage != LIVE) graph.setStage(live, LIVE);
        live.busy = true;
        graph.setStage(live, DECORATED);
        assertCountsMatch(graph);
        live.busy = false;
        assertTrue(graph.unfinishedCount() > 0);
        assertNotNull(graph.pickFor(live));
    }

    private static void finishJob(ColumnGraph graph, ColumnGraph.Pick done) {
        Column col = done.column();
        switch (done.job()) {
            case MAKE_TERRAIN -> {
                col.busy = false;
                graph.setStage(col, TERRAIN);
            }
            case DECORATE -> {
                for (Column n : col.neighbours) n.busy = false;
                graph.setStage(col, DECORATED);
            }
            case APPLY_DISTANT_WRITES -> {
                col.distantWrites = null;
                col.busy = false;
                graph.undoLightAround(col);
            }
            case SOLVE_LIGHT -> {
                col.busy = false;
                boolean stillValid = true;
                for (Column n : col.neighbours) {
                    n.readers--;
                    if (n.distantWrites != null) {
                        if (n.stage != LIVE) stillValid = false;
                    }
                }
                if (stillValid) graph.setStage(col, LIT);
            }
            default -> {}
        }
    }

    private static long oracleBestPickScore(ColumnGraph graph, LoadArea area, SaveBacklog saves) {
        long best = Long.MAX_VALUE;
        for (Column c : graph.all()) {
            ColumnJob job = ColumnGraph.nextJob(c);
            if (job == null) continue;
            if (!oracleMayStart(c, job, saves)) continue;
            long score = area.score(c.x, c.z, job.ring);
            if (score < best) best = score;
        }
        return best;
    }

    private static boolean oracleMayStart(Column c, ColumnJob job, SaveBacklog saves) {
        return switch (job) {
            case DECORATE -> {
                for (Column n : c.neighbours) if (n.inUse() || n.distantWrites != null) yield false;
                yield saves.isSaved(c.neighbours);
            }
            case APPLY_DISTANT_WRITES -> saves.isSaved(c.x, c.z);
            case SOLVE_LIGHT -> {
                for (Column n : c.neighbours) if (n.busy || n.distantWrites != null && n.stage != LIVE) yield false;
                yield true;
            }
            default -> true;
        };
    }

    private static long oracleBestFinishedScore(ColumnGraph graph, LoadArea area) {
        long best = Long.MAX_VALUE;
        for (Column c : graph.all()) {
            if (c.stage != LIT) continue;
            long score = area.score(c.x, c.z, 0);
            if (score < best) best = score;
        }
        return best;
    }

    private static void assertCountsMatch(ColumnGraph graph) {
        int unfinished = 0, lit = 0;
        for (Column c : graph.all()) {
            if (c.stage < LIT) unfinished++;
            else if (c.stage == LIT) lit++;
        }
        assertEquals(unfinished, graph.unfinishedCount());
        assertEquals(lit, graph.finishedCount());
    }

    private static Set<Long> coordsOf(ColumnGraph graph) {
        var coords = new HashSet<Long>();
        for (Column c : graph.all()) coords.add(ColumnGraph.key(c.x, c.z));
        return coords;
    }

    private static void pruneFar(ColumnGraph graph, LoadArea area, int limit) {
        var dropping = new ArrayList<Column>();
        for (Column c : graph.all()) if (!c.inUse() && area.distance(c.x, c.z) > limit) dropping.add(c);
        for (Column c : dropping) graph.remove(c);
    }
}
