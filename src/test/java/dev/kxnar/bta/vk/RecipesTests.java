package dev.kxnar.bta.vk;

import dev.kxnar.bta.vulkan.PipelineHistory;
import dev.kxnar.bta.vulkan.PipelineState;
import dev.kxnar.bta.vulkan.ShaderProgram;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Random;

/** What is remembered of a pipeline has to come back from the disk as it was. */
public final class RecipesTests {
    public static void run() {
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
        if (page.length != PipelineHistory.MOST * PipelineHistory.BYTES
                || !PipelineHistory.read(page).equals(all)) throw new AssertionError("recipes changed on disk");
        if (!PipelineHistory.read(Arrays.copyOf(page, page.length - 1)).isEmpty())
            throw new AssertionError("torn page");
        if (ShaderProgram.hash("a") == ShaderProgram.hash("b") || ShaderProgram.hash("") == 0)
            throw new AssertionError("identity");
    }
}
