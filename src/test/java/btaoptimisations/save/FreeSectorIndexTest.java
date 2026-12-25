package btaoptimisations.save;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** The index of free sectors in a region file, against a plain list. */
class FreeSectorIndexTest {
    @Test
    void findsTheSameSectorAsASearch() {
        Random random = new Random(12345);
        FreeSectorIndex sectors = new FreeSectorIndex(32);
        ArrayList<Boolean> plain = new ArrayList<>();
        for (int i = 0; i < 50000; i++) {
            if (i % 19 == 0) {
                sectors.add(false);
                plain.add(false);
            } else {
                int k = random.nextInt(plain.size());
                boolean free = random.nextInt(20) == 0;
                assertTrue(sectors.set(k, free) == plain.set(k, free));
            }
            assertTrue(sectors.indexOf(true) == plain.indexOf(true));
        }
    }
}
