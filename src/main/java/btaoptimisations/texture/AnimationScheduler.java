package btaoptimisations.texture;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Spreads the work for animated textures over all frames of a tick. BTA draws the next picture of all of them in the frame
 * with the tick, which already takes the longest. Here each picture is still drawn once per tick and in the same order.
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
    /** How many of them have been drawn in this tick. */
    private int done;

    /** To be called when a tick begins. Returns the textures that the last tick has not got to. Draw those now. */
    public List<T> tick(Collection<T> textures) {
        var late = all.subList(done, all.size());
        all = new ArrayList<>(textures);
        done = 0;
        return late;
    }

    /**
     * How many textures should be done when this part of the time until the next tick has passed. It starts with a tenth of
     * them and is done with all before the time is up, because nobody knows whether there will be another frame.
     */
    private int target(float part) {
        return Math.min(all.size(), (int) Math.ceil(all.size() * (part * 1.25 + 0.1)));
    }

    /** Whether {@link #takeDue} would return any. */
    public boolean hasDue(float part) {
        return target(part) > done;
    }

    /** Returns the textures to draw now, when this part of the time until the next tick has passed. */
    public List<T> takeDue(float part) {
        int to = Math.max(done, target(part));
        var next = all.subList(done, to);
        done = to;
        return next;
    }

    public void clear() {
        all = List.of();
        done = 0;
    }
}
