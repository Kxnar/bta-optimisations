package btaoptimisations.world;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.core.NextTickListEntry;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.world.World;

/** Private fields of BTA's World that we need. */
public interface WorldHooks {
    static WorldHooks of(World world) {
        return (WorldHooks) world;
    }

    /** Blocks that have already had their tick while {@code scheduledUpdatesAreImmediate}. */
    Set<NextTickListEntry> btaopt$immediatelyUpdated();

    /** Scheduled ticks, sorted by when they are due. */
    TreeSet<NextTickListEntry> btaopt$ticks();

    /** The same ticks as in {@link #btaopt$ticks}, which BTA uses to find out whether a block already waits for one. */
    Set<NextTickListEntry> btaopt$tickSet();

    /** Entities of unloaded columns. BTA takes them off its list in its next tick. */
    List<Entity> btaopt$unloadedEntities();

    /** While this is true, BTA is going through its list of block entities by index, so no entry may move. */
    boolean btaopt$isTickingBlockEntities();
}
