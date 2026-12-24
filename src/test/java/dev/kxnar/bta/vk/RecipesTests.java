package dev.kxnar.bta.vk;

import java.util.*;

/** What is remembered of a pipeline has to come back from the disk as it was. */
public final class RecipesTests {
    public static void run() {
        var random = new Random(84);
        var all = new ArrayList<Recipes.Recipe>();
        for (int i = 0; i < Recipes.MOST; i++)
            all.add(new Recipes.Recipe(
                    random.nextLong(),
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
                    random.nextBoolean()));
        byte[] page = Recipes.write(all);
        if (page.length != Recipes.MOST * Recipes.BYTES || !Recipes.read(page).equals(all))
            throw new AssertionError("recipes changed on disk");
        if (!Recipes.read(Arrays.copyOf(page, page.length - 1)).isEmpty()) throw new AssertionError("torn page");
        if (Program.hash("a") == Program.hash("b") || Program.hash("") == 0) throw new AssertionError("identity");
    }
}
