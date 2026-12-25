package dev.kxnar.bta.save;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ChunkSaveBatchTest {
    @Test
    void flushesWhenAnyOfTheseFilesWouldBeOneTooMany() {
        for (int open = 0; open <= 256; open++)
            for (int extra = 1; extra <= 3; extra++) {
                boolean flush = false;
                for (int i = 0; i < extra; i++) if (open + i >= 256) flush = true;
                assertTrue(ChunkSaveBatch.space(open, extra) != flush);
            }
    }
}
