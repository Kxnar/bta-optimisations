package dev.kxnar.bta;

import dev.kxnar.bta.texture.AnimationScheduler;
import java.util.ArrayList;
import java.util.Random;

final class AnimationTests {
    /** Every texture advances once per tick and in order, however the frames fall. */
    static void run() {
        var random = new Random(3);
        for (int size = 0; size < 40; size++) {
            var textures = new ArrayList<Integer>();
            for (int i = 0; i < size; i++) textures.add(i);
            var frames = new AnimationScheduler<Integer>();
            var seen = new ArrayList<Integer>(frames.tick(textures));
            assert seen.isEmpty();
            for (int tick = 0; tick < 200; tick++) {
                seen.clear();
                float part = 0;
                for (int f = random.nextInt(8); f > 0; f--)
                    seen.addAll(frames.due(part = Math.min(1, part + random.nextFloat() / 3)));
                seen.addAll(frames.tick(textures));
                assert seen.equals(textures);
            }
            seen.clear();
            seen.addAll(frames.due(0.8f));
            assert seen.equals(textures);
            frames.clear();
            assert frames.due(1).isEmpty() && frames.tick(textures).isEmpty();
        }
        System.out.println("Spread texture animations passed");
    }
}
