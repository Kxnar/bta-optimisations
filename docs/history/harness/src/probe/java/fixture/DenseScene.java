package fixture;

import net.minecraft.client.Minecraft;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.entity.TileEntitySign;
import net.minecraft.core.entity.vehicle.EntityBoat;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.TilePos;

/** A signed grid across both sides of both region boundaries. */
final class DenseScene {
    static final boolean ENABLED = Boolean.getBoolean("fixture.denseScene");
    private static boolean built;

    static void sign(World world, int x, int y, int z, boolean read) {
        String value = "Row " + x + "/" + z;
        if (!read) world.setBlockAndMetadataWithNotify(x, y, z, Blocks.SIGN_POST_PLANKS_OAK.id(), 8);
        if (!(world.getTileEntity(new TilePos(x, y, z)) instanceof TileEntitySign sign))
            throw new AssertionError("missing sign");
        if (read) {
            if (!value.equals(sign.signText[0]) || !"BTA 8.0.1".equals(sign.signText[1]))
                throw new AssertionError("sign text changed at " + x + "," + z);
        } else {
            sign.signText[0] = value;
            sign.signText[1] = "BTA 8.0.1";
            sign.setChanged();
        }
    }

    static void cargo(World world, TilePos p, boolean read) {
        sign(world, p.x, p.y + 1, p.z, read);
        if (!read) {
            if (!world.entityJoinedWorld(new EntityBoat(world, p.x + 3.5, p.y + 2, p.z + .5)))
                throw new AssertionError("missing boat");
        } else {
            var chunk = world.getChunkFromBlockCoords(p.x, p.z);
            int count = 0;
            for (int i = 0; i < 16; i++)
                for (var entity : chunk.getSection(i).entities) if (entity instanceof EntityBoat) count++;
            if (count != 1) throw new AssertionError("boat count " + count + " at " + p.x + "," + p.z);
        }
    }

    static boolean prepare(Minecraft minecraft, int quiet) {
        if (!ENABLED || built || quiet < 180) return false;
        var world = minecraft.currentWorld;
        int y = (int) Math.floor(minecraft.thePlayer.y);
        for (int z = 0; z < 6; z++)
            for (int x = -8; x < 8; x++) {
                int u = x + 8, v = z + 13;
                world.setBlockWithNotify(u, y + z - 1, v, Blocks.STONE.id());
                sign(world, u, y + z, v, false);
            }
        for (int i = 0; i < 12; i++) {
            int u = -3 + i * 2;
            world.setBlockWithNotify(u, y - 1, 11, Blocks.STONE.id());
            if (!world.entityJoinedWorld(new EntityBoat(world, u + .5, y + 1, 11.5)))
                throw new AssertionError("boat was not activated");
        }
        built = true;
        System.out.println("FIXTURE dense signs=96 boats=12");
        return true;
    }

    static void check(Minecraft minecraft) {
        if (!built) return;
        int count = 0;
        for (var tile : minecraft.renderGlobal.renderableTileEntities) if (tile instanceof TileEntitySign) count++;
        if (count != 96) throw new AssertionError("renderable signs=" + count);
        System.out.println("FIXTURE dense retained=" + count);
    }
}
