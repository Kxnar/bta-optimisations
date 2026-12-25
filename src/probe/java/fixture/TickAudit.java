package fixture;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.TilePosc;

/** Run only after the frame readback, never on a measured path. */
public final class TickAudit {
    private static DataOutputStream out;
    private static int callbacks;

    public static void tick(int id, TilePosc pos, boolean random) {
        if (out == null) return;
        try {
            out.writeInt(id);
            out.writeInt(pos.x());
            out.writeInt(pos.y());
            out.writeInt(pos.z());
            out.writeBoolean(random);
            callbacks++;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void verify(Minecraft minecraft) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        var world = minecraft.currentWorld;
        var player = minecraft.thePlayer;
        double x = player.x;
        Field seed = World.class.getDeclaredField("updateLCG");
        seed.setAccessible(true);
        seed.setInt(world, 1947385);
        Field cave = World.class.getDeclaredField("caveSoundCounter");
        cave.setAccessible(true);
        cave.setInt(world, 300);
        world.rand.setSeed(0xc0ffee);
        Method tick = World.class.getDeclaredMethod("updateBlocksAndPlayCaveSounds");
        tick.setAccessible(true);
        var positions = (LongOpenHashSet) Scenario.field(world, "positionsToUpdate");
        callbacks = 0;
        out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest));
        try {
            for (int iteration = 0; iteration < 32; ++iteration) {
                player.x = iteration >= 8 && iteration < 20 ? -0.25 : x;
                tick.invoke(world);
                if (positions.size() != 361) throw new AssertionError("tick footprint");
                for (var it = positions.iterator(); it.hasNext(); ) out.writeLong(it.nextLong());
                out.writeInt(seed.getInt(world));
                out.writeInt(cave.getInt(world));
                out.writeLong(world.rand.nextLong());
            }
        } finally {
            out = null;
            player.x = x;
        }
        if (callbacks == 0) throw new AssertionError("no random ticks");
        System.out.println("CHECK ticks-" + callbacks + " " + HexFormat.of().formatHex(digest.digest()));
    }
}
