package dev.kxnar.bta.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** The list of things to draw, against a plain one. */
class DrawEntriesTest {
    @Test
    void behavesLikeAnArrayList() {
        Random random = new Random(12345);
        Object[] pool = new Object[128];
        Arrays.setAll(pool, i -> new Object());
        var entries = new DrawEntries<Object>();
        var plain = new ArrayList<Object>();
        for (int i = 0; i < 50000; i++) {
            var entry = pool[random.nextInt(pool.length)];
            if (plain.contains(entry)) assertTrue(entries.remove(entry) == plain.remove(entry));
            else {
                entries.add(entry);
                plain.add(entry);
            }
            assertTrue(entries.size() == plain.size());
        }
        entries.add(pool[0]);
        plain.add(pool[0]);
        entries.add(pool[0]);
        plain.add(pool[0]);
        assertEquals(plain, entries);
    }
}
