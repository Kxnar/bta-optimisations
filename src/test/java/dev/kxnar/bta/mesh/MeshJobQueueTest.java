package dev.kxnar.bta.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class MeshJobQueueTest {
    private static final MeshColumn COLUMN = new MeshColumn(0);

    private final MeshJobQueue queue = new MeshJobQueue();

    private MeshJob add(double distance) {
        var job = new MeshJob(COLUMN, null, 1);
        job.distance = distance;
        queue.add(job);
        return job;
    }

    @Test
    void editsOvertakeTerrainAtEveryStageOfTheBuild() {
        var results = new MeshJobs.Results();
        var terrain = new ArrayList<MeshJob>();
        for (int i = 0; i < 821; i++) {
            var job = new MeshJob(COLUMN, null, 1);
            job.isTaken = true;
            results.add(job);
            terrain.add(job);
        }
        assertNull(results.poll(true));

        var waiting = new MeshJob(COLUMN, null, 2);
        var running = new MeshJob(COLUMN, null, 4);
        running.isTaken = true;
        var done = terrain.remove(600);
        results.promote(waiting);
        results.promote(running);
        results.promote(done);
        results.promote(done);
        results.add(running);
        waiting.isTaken = true;
        results.add(waiting);
        results.promote(waiting);

        assertSame(done, results.poll(true));
        assertSame(running, results.poll(false));
        assertSame(waiting, results.poll(true));
        assertNull(results.poll(true));
        assertEquals(terrain.size(), results.size());
        for (var job : terrain) assertSame(job, results.poll(false));
        assertNull(results.poll(false));
    }

    @Test
    void aPartlyUploadedColumnResumesBeforeTerrainAndCanStillBePromoted() {
        var results = new MeshJobs.Results();
        var paused = new MeshJob(COLUMN, null, 0xf0);
        paused.isTaken = true;
        var later = new MeshJob(COLUMN, null, 1);
        var edit = new MeshJob(COLUMN, null, 2);
        results.add(later);
        results.resumeNext(paused);
        results.promote(edit);
        results.add(edit);
        assertSame(edit, results.poll(false));
        assertSame(paused, results.poll(false));
        results.resumeNext(paused);
        results.promote(paused);
        assertSame(paused, results.poll(true));
        assertSame(later, results.poll(false));
        assertNull(results.poll(false));
    }

    @Test
    void givesTheNearestFirst() {
        var far = add(9);
        var near = add(1);
        var middle = add(4);
        assertSame(near, queue.takeNearest());
        assertSame(middle, queue.takeNearest());
        assertSame(far, queue.takeNearest());
        assertTrue(queue.isEmpty());
    }

    @Test
    void removesFromTheMiddle() {
        var random = new Random(5);
        List<MeshJob> expected = new ArrayList<>();
        // More than the queue has room for at first.
        for (int i = 0; i < 1000; i++) expected.add(add(random.nextInt(300)));
        for (int i = 0; i < 400; i++) {
            var job = expected.remove(random.nextInt(expected.size()));
            assertTrue(queue.remove(job));
            assertFalse(queue.remove(job));
        }
        assertHolds(expected);
    }

    @Test
    void sortsAgainAfterTheViewpointHasMoved() {
        List<MeshJob> expected = new ArrayList<>();
        for (int i = 0; i < 100; i++) expected.add(add(i));
        queue.updateDistances(job -> Math.abs(job.distance - 50));
        assertHolds(expected);
    }

    @Test
    void cancelsWhatIsLeft() {
        var job = add(3);
        queue.cancelAll();
        assertTrue(job.isCancelled);
        assertTrue(queue.isEmpty());
        assertFalse(queue.remove(job));
    }

    /** Takes everything out of the queue. */
    private void assertHolds(List<MeshJob> expected) {
        assertEquals(expected.size(), queue.size());
        expected.sort(Comparator.comparingDouble(job -> job.distance));
        for (var job : expected) assertEquals(job.distance, queue.takeNearest().distance);
        assertTrue(queue.isEmpty());
    }
}
