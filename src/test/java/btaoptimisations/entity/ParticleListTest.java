package btaoptimisations.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Particles are removed while others are added and moved, against a plain list. */
class ParticleListTest {
    @Test
    void behavesLikeAnArrayList() {
        Random random = new Random(12345);
        ParticleList<Integer> list = new ParticleList<>();
        ArrayList<Integer> expected = new ArrayList<>();
        for (int pass = 0; pass < 500; pass++) {
            for (int j = 0; j < 400; j++) {
                list.add(j);
                expected.add(j);
            }
            for (int i = 0; i < expected.size(); i++) {
                assertTrue(expected.get(i).equals(list.get(i)));
                if (random.nextBoolean()) {
                    assertTrue(expected.remove(i).equals(list.remove(i)));
                    i--;
                }
                if (random.nextInt(47) == 0 && !expected.isEmpty()) {
                    int k = random.nextInt(expected.size());
                    assertTrue(expected.remove(k).equals(list.remove(k)));
                    list.add(-1);
                    expected.add(-1);
                }
                assertTrue(list.size() == expected.size());
            }
            if (pass % 13 == 0) {
                list.clear();
                expected.clear();
            }
            list.compact();
            assertEquals(list, expected);
        }
    }
}
