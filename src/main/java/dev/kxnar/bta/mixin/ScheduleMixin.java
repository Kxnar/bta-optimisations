package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Neighbourhood;
import java.util.*;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.NextTickListEntry;
import net.minecraft.core.block.Block;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

/** Keep both Java sets, delays, entry IDs, immediate updates and the 1,000-entry boundary. */
@Mixin(value=World.class,remap=false)
abstract class ScheduleMixin {
    @Unique private static final boolean opt$checkSchedule=Boolean.getBoolean("btaopt.audit");
    @Unique private static int opt$removedTicks;
    @Shadow @Final private Set<NextTickListEntry> tickNextTickSet;

    @Unique private boolean opt$ordinary(Set<?> entries,Object value) {
        return entries==tickNextTickSet && entries.getClass()==HashSet.class && value.getClass()==NextTickListEntry.class
                && ((NextTickListEntry)value).block.getClass()==Block.class;
    }

    // These are adjacent contains/add calls on a private set, after delay assignment.
    // Do not change the distinct immediate-update guard at ordinal zero.
    @Redirect(method="scheduleBlockUpdate(Lnet/minecraft/core/world/pos/TilePosc;Lnet/minecraft/core/block/Block;J)V",at=@At(value="INVOKE",ordinal=1,
            target="Ljava/util/Set;contains(Ljava/lang/Object;)Z"),allow=1)
    private boolean opt$reserve(Set<NextTickListEntry> entries,Object value) {
        return opt$ordinary(entries,value) ? !entries.add((NextTickListEntry)value) : entries.contains(value);
    }

    @Redirect(method="scheduleBlockUpdate(Lnet/minecraft/core/world/pos/TilePosc;Lnet/minecraft/core/block/Block;J)V",at=@At(value="INVOKE",ordinal=1,
            target="Ljava/util/Set;add(Ljava/lang/Object;)Z"),allow=1)
    private boolean opt$publish(Set<NextTickListEntry> entries,Object value) {
        return opt$ordinary(entries,value) || entries.add((NextTickListEntry)value);
    }

    // Java just read first() and compared its deadline. No callback intervenes.
    @Redirect(method="tickPendingTicks",at=@At(value="INVOKE",
            target="Ljava/util/TreeSet;remove(Ljava/lang/Object;)Z"),allow=1)
    private boolean opt$pop(TreeSet<NextTickListEntry> queue,Object entry) {
        if (queue.getClass()!=TreeSet.class || entry.getClass()!=NextTickListEntry.class) return queue.remove(entry);
        NextTickListEntry first=queue.pollFirst();
        if (opt$checkSchedule) {
            if (entry!=first) throw new AssertionError("deadline order");
            if (++opt$removedTicks==1000) System.out.println("AUDIT ordered deadlines=1000");
        }
        return true;
    }

    @Redirect(method="scheduleBlockUpdate(Lnet/minecraft/core/world/pos/TilePosc;Lnet/minecraft/core/block/Block;J)V",at=@At(value="INVOKE",target=
            "Lnet/minecraft/core/world/World;areBlocksLoaded(Lnet/minecraft/core/world/pos/TilePosc;I)Z"),allow=1)
    private boolean opt$range(World world,TilePosc pos,int radius) {
        if (radius!=8 || pos.getClass()!=TilePos.class) return world.areBlocksLoaded(pos,radius);
        return opt$deadlineLoaded(world,pos.x()-8,pos.y()-8,pos.z()-8,pos.x()+8,pos.y()+8,pos.z()+8);
    }

    @Redirect(method={"scheduleBlockUpdate(Lnet/minecraft/core/world/pos/TilePosc;Lnet/minecraft/core/block/Block;J)V","tickPendingTicks"},at=@At(value="INVOKE",target=
            "Lnet/minecraft/core/world/World;areBlocksLoaded(IIIIII)Z"),require=2,allow=2)
    private boolean opt$deadlineLoaded(World world,int x,int y,int z,int maxX,int maxY,int maxZ) {
        if (world.getClass()==WorldClient.class && (maxX>>4)-(x>>4)==1 && (maxZ>>4)-(z>>4)==1
                && world.getChunkProvider() instanceof Neighbourhood provider)
            return provider.btaopt$loaded(x>>4,z>>4,maxX>>4,maxZ>>4);
        return world.areBlocksLoaded(x,y,z,maxX,maxY,maxZ);
    }
}
