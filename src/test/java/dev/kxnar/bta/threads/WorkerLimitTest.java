package dev.kxnar.bta.threads;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** The requested limit before applying the user's minimum and maximum. */
class WorkerLimitTest {
    private static final long TARGET = Long.getLong("btaopt.frameMicros", 5500) * 1000;

    @Test
    void saturatedWorkersRecoverWhileFramesAreNearTheTarget() {
        assertEquals(2, WorkerLimit.nextLimit(1, TARGET, true, 3));
        assertEquals(3, WorkerLimit.nextLimit(2, TARGET, true, 3));
        assertEquals(3, WorkerLimit.nextLimit(3, TARGET, true, 3));
        assertEquals(1, WorkerLimit.nextLimit(1, TARGET, true, 1));
        assertEquals(1, WorkerLimit.nextLimit(1, TARGET, false, 3));
    }

    @Test
    void backsOffUnderPressureEvenIfAllWorkersAreBusy() {
        assertEquals(3, WorkerLimit.nextLimit(4, TARGET + 1, true, 3));
        assertEquals(2, WorkerLimit.nextLimit(3, TARGET * 2, true, 3));
        assertEquals(1, WorkerLimit.nextLimit(2, TARGET * 2, true, 3));
        assertEquals(4, WorkerLimit.nextLimit(8, TARGET * 3, true, 3));
    }

    @Test
    void idleFramesDoNotOpenTheWholePoolForTheNextBurst() {
        assertEquals(5, WorkerLimit.nextLimit(6, TARGET / 2, false, 3));
        assertEquals(3, WorkerLimit.nextLimit(3, TARGET / 2, false, 3));
        assertEquals(4, WorkerLimit.nextLimit(3, TARGET / 2, true, 3));
    }
}
