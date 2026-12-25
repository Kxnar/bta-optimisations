package fixture;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.nbt.tags.CompoundTag;
import java.lang.reflect.Proxy;
import net.minecraft.client.Minecraft;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.net.command.CommandSource;
import net.minecraft.core.net.command.commands.CommandClone;
import net.minecraft.core.net.command.commands.CommandClone.*;
import net.minecraft.core.net.command.helpers.BlockInput;
import net.minecraft.core.net.command.helpers.IntegerCoordinate;
import net.minecraft.core.net.command.helpers.IntegerCoordinates;
import net.minecraft.core.net.command.util.CommandHelper;
import net.minecraft.core.world.World;

final class CloneCheck {
    private static WorldAndPosition pos(World world, int x, int y, int z) throws Exception {
        var ctor = WorldAndPosition.class.getDeclaredConstructor(World.class, IntegerCoordinates.class);
        ctor.setAccessible(true);
        return ctor.newInstance(
                world,
                new IntegerCoordinates(
                        new IntegerCoordinate(false, x),
                        new IntegerCoordinate(false, y),
                        new IntegerCoordinate(false, z)));
    }

    static void verify(Minecraft minecraft) throws Exception {
        var trace = new Checks();
        var out = trace.data;
        var world = minecraft.currentWorld;
        var source = (CommandSource) Proxy.newProxyInstance(
                CommandSource.class.getClassLoader(),
                new Class<?>[] {CommandSource.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getCoordinates" -> null;
                    case "sendTranslatableMessage" -> {
                        out.writeUTF((String) args[0]);
                        yield null;
                    }
                    default -> throw new AssertionError("unexpected clone callback " + method);
                });
        for (int x = -19; x <= -12; x++)
            for (int z = -8; z <= 7; z++) {
                world.setBlockWithNotify(x, 110, z, ((x + z) & 1) == 0 ? Blocks.STONE.id() : Blocks.BASALT.id());
                world.setBlockMetadataWithNotify(x, 110, z, (x - z) & 15);
            }
        var start = pos(world, -19, 110, -8);
        var end = pos(world, -12, 110, 7);
        var overlap = pos(world, -18, 110, -8);
        var target = pos(world, 8, 110, -8);
        try {
            CommandClone.clone(source, start, pos(world, -12, 112, 7), pos(world, -18, 111, 0), null, CloneMode.NORMAL);
            throw new AssertionError("allowed normal overlap");
        } catch (CommandSyntaxException expected) {
            out.writeUTF(expected.getMessage());
        }
        // The pinned containsPoint test is strict. A destination on the boundary is permitted.
        out.writeInt(CommandClone.clone(source, start, end, overlap, null, CloneMode.NORMAL));
        out.writeInt(CommandClone.clone(source, start, end, overlap, null, CloneMode.FORCE));
        out.writeInt(CommandClone.clone(
                source, start, end, target, new BlockInput(Blocks.AIR, 0, new CompoundTag()), CloneMode.NORMAL));
        world.setBlockWithNotify(8, 110, -8, Blocks.FURNACE_STONE_IDLE.id());
        var tile = world.getTileEntity(8, 110, -8);
        if (tile == null) throw new AssertionError("missing filter tile");
        var filter = new BlockInput(
                Blocks.FURNACE_STONE_IDLE, world.getBlockMetadata(8, 110, -8), CommandHelper.tagFrom(tile));
        out.writeInt(CommandClone.clone(source, start, start, target, filter, CloneMode.FORCE));
        if (world.getBlockId(8, 110, -8) != world.getBlockId(-19, 110, -8)) throw new AssertionError("tile tag lost");
        CompoundTag mismatch = new CompoundTag();
        mismatch.putInt("fixture", 7);
        out.writeInt(CommandClone.clone(
                source,
                end,
                end,
                target,
                new BlockInput(world.getBlock(8, 110, -8), world.getBlockMetadata(8, 110, -8), mismatch),
                CloneMode.FORCE));
        out.writeInt(CommandClone.clone(source, start, end, pos(world, -3, 110, -8), null, CloneMode.MOVE));
        for (int x = -20; x <= 16; x++)
            for (int z = -8; z <= 7; z++) {
                out.writeInt(world.getBlockId(x, 110, z));
                out.writeInt(world.getBlockMetadata(x, 110, z));
            }
        for (boolean unloadedSource : new boolean[] {true, false}) {
            var far = pos(world, 90000, 110, -8);
            var from = unloadedSource ? far : target;
            try {
                CommandClone.clone(source, from, from, unloadedSource ? target : far, null, CloneMode.FORCE);
                throw new AssertionError("allowed unloaded endpoint");
            } catch (CommandSyntaxException expected) {
                out.writeUTF(expected.getMessage());
                out.writeBoolean(world.noNeighborUpdate);
            } finally {
                world.noNeighborUpdate = false;
            }
        }
        trace.report("clone-592");
    }
}
