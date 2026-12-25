package dev.kxnar.bta.worldgen;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.core.NextTickListEntry;
import net.minecraft.core.entity.Entity;

/** Mixed into World. */
public interface WorkerWorldHooks {
    Set<NextTickListEntry> btaopt$immediatelyUpdated();

    TreeSet<NextTickListEntry> btaopt$ticks();

    Set<NextTickListEntry> btaopt$tickSet();
    /** Entities of unloaded columns. BTA takes them off its list in its next tick. */
    List<Entity> btaopt$unloadedEntities();
    /** Whether BTA is going through its list of block entities, by index. */
    boolean btaopt$tickingBlockEntities();
}
