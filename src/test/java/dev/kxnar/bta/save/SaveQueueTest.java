package dev.kxnar.bta.save;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.LinkedList;
import java.util.Queue;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** The queue of chunks to save, against a plain one. */
class SaveQueueTest {
    @Test
    void behavesLikeALinkedList() {
        Random random = new Random(12345);
        SaveQueue<Object> queue = new SaveQueue<>(Object.class);
        assertFalse(queue.hasAny());
        assertFalse(queue.mentions(0, 0));
        Queue<Object> plain = new LinkedList<>();
        Object[] pool = new Object[128];
        Arrays.setAll(pool, i -> new Object());
        for (int i = 0; i < 50000; i++) {
            Object entry = pool[random.nextInt(pool.length)];
            assertTrue(queue.contains(entry) == plain.contains(entry));
            queue.add(entry);
            plain.add(entry);
            if (plain.size() > 48) assertTrue(queue.remove() == plain.remove());
            assertArrayEquals(queue.toArray(), plain.toArray());
        }
    }
}
