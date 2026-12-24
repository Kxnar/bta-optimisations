package dev.kxnar.bta.world;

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

    /** The blocks that wait for a tick, by time. */
    TreeSet<NextTickListEntry> btaopt$ticks();

    /** The same blocks, to find out whether one is waiting. */
    Set<NextTickListEntry> btaopt$tickSet();

    /** Entities of unloaded columns. BTA takes them off its list in its next tick. */
    List<Entity> btaopt$unloadedEntities();

    /** Whether BTA is going through its list of block entities, by index. */
    boolean btaopt$tickingBlockEntities();
}
