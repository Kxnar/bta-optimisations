package dev.kxnar.bta.world;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ChunkMemoryPoolTest {
    @Test
    void onlyReturningToTheTitleScreenRestartsFilling() {
        var overworld = ChunkMemoryPool.worldOpening();
        var nether = ChunkMemoryPool.worldOpening();
        assertFalse(ChunkMemoryPool.isCurrent(overworld));
        assertFalse(ChunkMemoryPool.worldClosed(overworld));
        assertTrue(ChunkMemoryPool.isCurrent(nether));

        var returned = ChunkMemoryPool.worldOpening();
        assertFalse(ChunkMemoryPool.isCurrent(nether));
        assertFalse(ChunkMemoryPool.worldClosed(nether));
        assertTrue(ChunkMemoryPool.isCurrent(returned));
        assertTrue(ChunkMemoryPool.worldClosed(returned));
        assertFalse(ChunkMemoryPool.worldClosed(returned));
    }
}
