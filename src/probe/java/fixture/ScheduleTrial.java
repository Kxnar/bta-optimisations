package fixture;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.client.Minecraft;
import net.minecraft.core.NextTickListEntry;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;

/** Observe the exact deadline callback order, including a callback that queues itself again. */
public final class ScheduleTrial {
    private static Checks trace;
    private static int calls;
    private static boolean enqueue;

    public static void visit(Block<?> block, World world, TilePosc pos, boolean random) {
        if (trace == null) return;
        if (block != Blocks.AIR || random) throw new AssertionError("unexpected deadline callback");
        calls++;
        try {
            trace.data.writeInt(pos.x());
            trace.data.writeInt(pos.y());
            trace.data.writeInt(pos.z());
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        if (enqueue) {
            enqueue = false;
            world.scheduleBlockUpdate(pos, block, -10);
        }
    }

    @SuppressWarnings("unchecked")
    static void run(Minecraft minecraft, boolean timed) throws Exception {
        World world = minecraft.currentWorld;
        var sorted = (TreeSet<NextTickListEntry>) Scenario.field(world, "tickNextTickList");
        var members = (Set<NextTickListEntry>) Scenario.field(world, "tickNextTickSet");
        var immediate = (Set<NextTickListEntry>) Scenario.field(world, "immediatelyUpdatedPositions");
        var old = new TreeSet<>(sorted);
        var oldMembers = new HashSet<>(members);
        var oldImmediate = new HashSet<>(immediate);
        boolean flag = world.scheduledUpdatesAreImmediate;
        sorted.clear();
        members.clear();
        immediate.clear();
        try {
            for (int pass = 0; pass < (timed ? 4 : 1); pass++) {
                trace = new Checks();
                calls = 0;
                // The clone fixture leaves a moved structure at Y=110.
                var cursor = new TilePos(1, 120, 1);
                if (world.getBlockType(cursor) != Blocks.AIR) throw new AssertionError("occupied deadline fixture");
                world.scheduledUpdatesAreImmediate = true;
                world.scheduleBlockUpdate(cursor, Blocks.AIR, 5000);
                world.scheduleBlockUpdate(cursor, Blocks.AIR, 0);
                world.scheduledUpdatesAreImmediate = false;
                if (calls != 1 || sorted.size() != 1 || members.size() != 1)
                    throw new AssertionError("immediate duplicate calls=" + calls + " queues=" + sorted.size() + "/"
                            + members.size() + " immediate=" + immediate.size() + " block="
                            + world.getBlockType(cursor).id() + " loaded=" + world.areBlocksLoaded(cursor, 8));
                if (world.tickPendingTicks(true) || calls != 2)
                    throw new AssertionError("immediate drain calls=" + calls);
                immediate.clear();
                world.scheduleBlockUpdate(cursor.set(4096, 114, -4096), Blocks.AIR, 0);
                if (!sorted.isEmpty()) throw new AssertionError("unloaded deadline");
                int count = timed ? 32768 : 4096;
                enqueue = true;
                long start = System.nanoTime();
                for (int i = 0; i < count; i++) {
                    cursor.set((i & 31) - 16, 72 + (i >> 10), (i >> 5 & 31) - 16);
                    world.scheduleBlockUpdate(cursor, Blocks.AIR, i % 11 - 3);
                    world.scheduleBlockUpdate(cursor, Blocks.AIR, -250);
                    if ((i & 31) == 0) world.scheduleBlockUpdate(cursor, Blocks.STONE, 0);
                }
                if (sorted.size() != count + count / 32 || members.size() != sorted.size())
                    throw new AssertionError("uniqueness");
                for (int step = 0; step < 100; step++) {
                    int before = sorted.size();
                    boolean more = world.tickPendingTicks(false);
                    if (!more || members.size() != sorted.size() || before - sorted.size() > 1000)
                        throw new AssertionError("deadline boundary");
                    trace.data.writeInt(sorted.size());
                    if (before == sorted.size()) break;
                }
                if (sorted.size() != count - (count / 11 * 4 + Math.min(count % 11, 4)))
                    throw new AssertionError("future entries consumed");
                while (!sorted.isEmpty()) {
                    int expected = Math.max(0, sorted.size() - 1000);
                    if (world.tickPendingTicks(true) != (expected > 0)
                            || sorted.size() != expected
                            || members.size() != expected) throw new AssertionError("forced drain");
                    trace.data.writeInt(expected);
                }
                long dt = System.nanoTime() - start;
                if (calls != count + 3 || enqueue) throw new AssertionError("missed requeue " + calls);
                if (timed) System.out.println("DEADLINES " + pass + " " + dt + " " + trace.finish());
                else trace.report("deadlines-4096");
                trace = null;
            }
        } finally {
            trace = null;
            world.scheduledUpdatesAreImmediate = flag;
            sorted.clear();
            sorted.addAll(old);
            members.clear();
            members.addAll(oldMembers);
            immediate.clear();
            immediate.addAll(oldImmediate);
        }
    }
}
