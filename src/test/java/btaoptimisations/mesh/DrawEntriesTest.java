package btaoptimisations.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** The list of things to draw, against a plain one. */
class DrawEntriesTest {
    @Test
    void behavesLikeAnArrayList() {
        var random = new Random(12345);
        var entries = new DrawEntries<Integer>();
        var plain = new ArrayList<Integer>();
        for (int i = 0; i < 5000; i++) {
            Integer entry = random.nextInt(128);
            if (plain.contains(entry)) {
                assertTrue(entries.remove(entry));
                plain.remove(entry);
            } else {
                assertFalse(entries.remove(entry));
                entries.add(entry);
                plain.add(entry);
            }
            assertEquals(plain.size(), entries.size());
        }
        assertEquals(plain, entries);
        for (int i = 0; i < plain.size(); i++) assertEquals(plain.get(i), entries.get(i));
        assertThrows(IllegalArgumentException.class, () -> entries.add(plain.get(0)));
    }
}
