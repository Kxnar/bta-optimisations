package dev.kxnar.bta.mesh;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Verifies batch cancellation in {@link MeshJobs}. */
class MeshJobsTest {
    @Test
    void batchCancelRemovesQueuedAndUrgentJobsAndLeavesOthers() {
        var jobs = new MeshJobs();
        var col = new MeshColumn(0);
        var queuedA = new MeshJob(col, null, 1);
        queuedA.distance = 1;
        var queuedB = new MeshJob(col, null, 1);
        queuedB.distance = 2;
        var kept = new MeshJob(col, null, 1);
        kept.distance = 3;
        var urgentJob = new MeshJob(col, null, 1);
        var takenJob = new MeshJob(col, null, 1);
        takenJob.isTaken = true;

        jobs.add(List.of(queuedA, queuedB, kept));
        jobs.addUrgent(urgentJob);

        jobs.cancelAll(List.of(queuedA, queuedB, urgentJob, takenJob));

        assertTrue(queuedA.isCancelled);
        assertTrue(queuedB.isCancelled);
        assertTrue(urgentJob.isCancelled);
        assertTrue(takenJob.isCancelled);
        assertFalse(kept.isCancelled);
        assertEqualsInDescription(jobs.describe(), "waiting=1", "urgent=0");

        jobs.cancelAll();
        assertTrue(kept.isCancelled);
    }

    private static void assertEqualsInDescription(String description, String... fragments) {
        for (String fragment : fragments) assertTrue(description.contains(fragment), description);
    }
}
