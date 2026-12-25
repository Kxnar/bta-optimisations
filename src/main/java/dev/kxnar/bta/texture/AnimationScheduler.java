package dev.kxnar.bta.texture;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * BTA draws the next picture of every animated texture in the tick, on top of
 * everything else that makes this frame the longest. Here each picture is still
 * made once per tick and in the same order, but over the frames until the next one.
 */
public final class AnimationScheduler<T> {
    public interface Sliced {
        void btaopt$slice(float partialTicks);
    }

    public interface Trackable {
        void btaopt$clearDirty();

        boolean btaopt$dirty();
    }

    private List<T> all = List.of();
    private int done;

    /** A tick begins. Returns what the last one still owes, and plans this one. */
    public List<T> tick(Collection<T> textures) {
        var late = all.subList(done, all.size());
        all = new ArrayList<>(textures);
        done = 0;
        return late;
    }

    /** Whether any texture is due at this point in the tick. */
    public boolean hasDue(float part) {
        return Math.min(all.size(), (int) Math.ceil(all.size() * (part * 1.25 + 0.1))) > done;
    }

    /** What is due when this much of the tick has passed. Ends a little early, for the frame that is not coming. */
    public List<T> due(float part) {
        int to = Math.max(done, Math.min(all.size(), (int) Math.ceil(all.size() * (part * 1.25 + 0.1))));
        var next = all.subList(done, to);
        done = to;
        return next;
    }

    /** The textures were replaced. */
    public void clear() {
        all = List.of();
        done = 0;
    }
}
