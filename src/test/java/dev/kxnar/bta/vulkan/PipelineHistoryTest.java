package dev.kxnar.bta.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** The pipelines of earlier sessions, which are remembered on disk. */
class PipelineHistoryTest {
    @Test
    void comesBackFromTheDiskAsItWas() {
        var random = new Random(84);
        var all = new ArrayList<PipelineHistory.Recipe>();
        for (int i = 0; i < PipelineHistory.MOST; i++)
            all.add(new PipelineHistory.Recipe(
                    random.nextLong(),
                    new PipelineState(
                            random.nextInt(),
                            random.nextInt(),
                            random.nextInt(),
                            random.nextInt(),
                            random.nextInt(),
                            random.nextInt(),
                            random.nextBoolean(),
                            random.nextInt(),
                            random.nextInt(),
                            random.nextInt(),
                            random.nextBoolean(),
                            random.nextLong(),
                            random.nextLong(),
                            random.nextBoolean(),
                            random.nextBoolean(),
                            random.nextLong(),
                            random.nextInt(),
                            random.nextBoolean())));
        byte[] page = PipelineHistory.write(all);
        assertEquals(PipelineHistory.MOST * PipelineHistory.BYTES, page.length);
        assertEquals(all, PipelineHistory.read(page));
        assertEquals(List.of(), PipelineHistory.read(Arrays.copyOf(page, page.length - 1)), "an incomplete file");
    }

    @Test
    void shadersAreToldApart() {
        assertNotEquals(ShaderProgram.hash("a"), ShaderProgram.hash("b"));
        assertNotEquals(0, ShaderProgram.hash(""));
    }
}
