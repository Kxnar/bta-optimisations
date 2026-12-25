package btaoptimisations.mixin.world;

import btaoptimisations.world.WorldHooks;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.core.NextTickListEntry;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.world.World;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** Gives access to the fields in {@link WorldHooks}. */
@Mixin(value = World.class, remap = false)
abstract class WorldHooksMixin implements WorldHooks {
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
    public Set<NextTickListEntry> btaopt$immediatelyUpdated() {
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
    public List<Entity> btaopt$unloadedEntities() {
        return entitiesToRemove;
    }

    @Override
    public boolean btaopt$isTickingBlockEntities() {
        return updatingTileEntities;
    }
}
