package dev.kxnar.bta.mixin;

import dev.kxnar.bta.site.SiteHooks;
import java.util.*;
import net.minecraft.core.NextTickListEntry;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.world.World;
import org.spongepowered.asm.mixin.*;

@Mixin(value = World.class, remap = false)
abstract class SiteWorldMixin implements SiteHooks {
    @Shadow
    @Final
    private Set<NextTickListEntry> immediatelyUpdatedPositions;

    @Shadow
    @Final
    private TreeSet<NextTickListEntry> tickNextTickList;

    @Shadow
    @Final
    private Set<NextTickListEntry> tickNextTickSet;

    @Shadow
    @Final
    private List<Entity> entitiesToRemove;

    @Shadow
    private boolean updatingTileEntities;

    @Override
    public Set<NextTickListEntry> btaopt$immediate() {
        return immediatelyUpdatedPositions;
    }

    @Override
    public TreeSet<NextTickListEntry> btaopt$ticks() {
        return tickNextTickList;
    }

    @Override
    public Set<NextTickListEntry> btaopt$tickSet() {
        return tickNextTickSet;
    }

    @Override
    public List<Entity> btaopt$departing() {
        return entitiesToRemove;
    }

    @Override
    public boolean btaopt$ticking() {
        return updatingTileEntities;
    }
}
