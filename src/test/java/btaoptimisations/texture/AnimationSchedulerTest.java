package btaoptimisations.texture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Animated textures advance a few at a time over the frames of a tick. */
class AnimationSchedulerTest {
    @Test
    void everyTextureAdvancesOncePerTickAndInOrder() {
        var random = new Random(3);
        for (int size = 0; size < 40; size++) {
            var textures = new ArrayList<Integer>();
            for (int i = 0; i < size; i++) textures.add(i);
            var frames = new AnimationScheduler<Integer>();
            var seen = new ArrayList<Integer>(frames.tick(textures));
            assertTrue(seen.isEmpty());
            for (int tick = 0; tick < 200; tick++) {
                seen.clear();
                float part = 0;
                for (int f = random.nextInt(8); f > 0; f--)
                    seen.addAll(frames.takeDue(part = Math.min(1, part + random.nextFloat() / 3)));
                seen.addAll(frames.tick(textures));
                assertEquals(textures, seen);
            }
            seen.clear();
            seen.addAll(frames.takeDue(0.8f));
            assertEquals(textures, seen);
            frames.clear();
            assertTrue(frames.takeDue(1).isEmpty() && frames.tick(textures).isEmpty());
        }
    }
}
